package com.sonymobile.extmonitorapp.uvc;

import android.app.Activity;
import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.util.Log;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Toast;

import com.jiangdg.usb.USBMonitor;
import com.jiangdg.uvc.UVCCamera;
import com.jiangdg.utils.Size;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Bridges the open source UVC camera stack (com.jiangdg.*) into the Sony
 * External Monitor app. The Sony app only knows how to preview through
 * Camera2; on phones whose camera HAL does not expose the USB camera as an
 * external Camera2 device we take over the same SurfaceView and render the
 * UVC stream directly.
 */
public final class UvcPreviewBridge {
    private static final String TAG = "UvcPreviewBridge";
    private static UvcPreviewBridge sInstance;
    private static Context sAppContext;
    private static volatile boolean sCrashHandlerInstalled;

    private final Activity mActivity;
    private final SurfaceView mSurfaceView;
    private final SurfaceHolder mHolder;
    private final Object mFragment;

    private USBMonitor mMonitor;
    private UVCCamera mCamera;
    private boolean mOpened;
    private boolean mStarting;
    private int mOpenRetry;
    private android.media.ImageWriter mFeedWriter;
    private byte[] mFeedBuf;
    private boolean mFeedWarned;
    private boolean mFeedOk;
    private int mWidth = 1920;
    private int mHeight = 1080;
    private volatile long mLastFrameMs;
    private int mRestartAttempts;
    private boolean mWatchdogPosted;
    private boolean mOverlayCleared;
    private long mLastUiCheckMs;

    private UvcPreviewBridge(Activity activity, SurfaceView surfaceView, Object fragment) {
        mActivity = activity;
        mSurfaceView = surfaceView;
        mHolder = surfaceView.getHolder();
        mFragment = fragment;
        startWatchdog();
    }

    public static synchronized UvcPreviewBridge get(Activity activity, View root, Object fragment) {
        if (sInstance != null
                && (sInstance.mActivity != activity || sInstance.mFragment != fragment)) {
            // Activity was recreated (e.g. after granting USB permission) - rebind to
            // the new fragment, otherwise setPreviewSize() keeps hitting a dead one.
            Log.i(TAG, "get: rebinding to new activity/fragment");
            try {
                UvcRecorder.stop();
            } catch (Throwable ignore) {
            }
            sInstance.stop();
            sInstance = null;
        }
        if (sInstance == null) {
            View surface = findSurfaceView(activity, root);
            if (surface == null) {
                return null;
            }
            sInstance = new UvcPreviewBridge(activity, (SurfaceView) surface, fragment);
        }
        return sInstance;
    }

    private static View findSurfaceView(Activity activity, View root) {
        if (root == null) {
            return null;
        }
        try {
            int id = activity.getResources().getIdentifier("surface", "id", activity.getPackageName());
            if (id != 0) {
                View v = root.findViewById(id);
                if (v instanceof SurfaceView) {
                    return v;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "findSurfaceView", t);
        }
        return null;
    }

    public static boolean isUvcAttached(Context context) {
        return findDevice(context) != null;
    }

    public static UsbDevice findDevice(Context context) {
        try {
            UsbManager manager = (UsbManager) context.getSystemService(Context.USB_SERVICE);
            if (manager == null) {
                return null;
            }
            for (UsbDevice device : manager.getDeviceList().values()) {
                if (looksLikeUvc(device)) {
                    return device;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "findDevice", t);
        }
        return null;
    }

    static boolean looksLikeUvc(UsbDevice device) {
        if (device == null) {
            return false;
        }
        try {
            if (device.getDeviceClass() == 14) {
                return true;
            }
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                if (device.getInterface(i).getInterfaceClass() == 14) {
                    return true;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "looksLikeUvc", t);
        }
        return false;
    }

    /**
     * Called from the patched MonitorProFragmentBase#openCamera() when Camera2
     * reported no external camera. Always takes over (also when no device is
     * attached yet) so that plugging the camera in later still works.
     */
    public static boolean tryStart(Activity activity, View root, Object fragment) {
        try {
            Log.i(TAG, "tryStart");
            if (activity == null || root == null) {
                Log.i(TAG, "tryStart: activity/view null");
                return false;
            }
            if (sAppContext == null) {
                sAppContext = activity.getApplicationContext();
            }
            UvcRecorder.setContext(activity);
            installCrashHandler();
            UvcPreviewBridge bridge = get(activity, root, fragment);
            if (bridge == null) {
                Log.i(TAG, "tryStart: preview surface not found");
                return false;
            }
            bridge.start();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "tryStart failed", t);
            return false;
        }
    }

    private void start() {
        if (mMonitor == null) {
            Log.i(TAG, "start");
            // Give Sony a sane preview size right away: taps/gestures can happen
            // before the camera is attached and ZoomController would NPE on null.
            applySonyPreviewSize(mWidth, mHeight);
            mMonitor = new USBMonitor(mActivity, mListener);
            mMonitor.register();
            mSurfaceView.getHolder().addCallback(mHolderCallback);
        }
        ensurePreview();
    }

    private void ensurePreview() {
        if (mMonitor == null || mOpened || mStarting) {
            return;
        }
        mActivity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                UsbDevice device = findDevice(mActivity);
                diag("ensurePreview opened=" + mOpened + " device=" + (device != null));
                if (device == null) {
                    setNoCameraUi(true);
                    toast("UVC 模式：等待 USB 摄像头接入");
                    return;
                }
                if (mMonitor == null) {
                    return;
                }
                if (mMonitor.hasPermission(device)) {
                    openDevice(device);
                } else {
                    Log.i(TAG, "start: request permission");
                    toast("请允许 USB 权限");
                    mMonitor.requestPermission(device);
                }
            }
        });
    }


    /** Sony owns the "no video device" screen; toggle it through its own methods. */
    private void setNoCameraUi(final boolean show) {
        final Object frag = mFragment;
        if (frag == null || mActivity == null) {
            return;
        }
        if (show) {
            mOverlayCleared = false;
        }
        diag("no-camera ui " + (show ? "show" : "hide"));
        mActivity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                String name = show ? "showNoCameraView" : "hideNoCameraView";
                try {
                    Class<?> c = frag.getClass();
                    while (c != null) {
                        try {
                            java.lang.reflect.Method m = c.getDeclaredMethod(name);
                            m.setAccessible(true);
                            m.invoke(frag);
                            Log.i(TAG, name + " ok");
                            return;
                        } catch (NoSuchMethodException e) {
                            c = c.getSuperclass();
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, name, t);
                }
                try {
                    java.lang.reflect.Field f = findField(frag.getClass(), "mNoCameraView");
                    if (f != null) {
                        f.setAccessible(true);
                        Object v = f.get(frag);
                        if (v instanceof View) {
                            ((View) v).setVisibility(show ? View.VISIBLE : View.GONE);
                            Log.i(TAG, name + " via field");
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, name + " field", t);
                }
                if (!show) {
                    // Sony's state machine can repaint the overlay right after we hide
                    // it; make sure it stays gone while real frames are flowing.
                    mActivity.getWindow().getDecorView().postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (mOverlayCleared) {
                                hideNoCameraViewDirect(frag);
                            }
                        }
                    }, 500L);
                }
            }
        });
    }

    /**
     * UVC sometimes never delivers the first frame after plug-in or a mode
     * switch; if that happens we tear the session down and reopen it.
     */
    /**
     * Sony's state machine keeps re-showing the "no input signal" overlay because
     * it never learns that our UVC camera is alive. While frames are flowing we
     * simply keep that layer down.
     */
    private void enforcePreviewVisible() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - mLastUiCheckMs < 1000L) {
            return;
        }
        mLastUiCheckMs = now;
        final Object frag = mFragment;
        if (frag == null || mActivity == null) {
            return;
        }
        mActivity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.lang.reflect.Field f = findField(frag.getClass(), "mNoCameraView");
                    if (f != null) {
                        f.setAccessible(true);
                        Object v = f.get(frag);
                        if (v instanceof View && ((View) v).getVisibility() != View.GONE) {
                            ((View) v).setVisibility(View.GONE);
                            diag("overlay forced gone");
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "enforce overlay", t);
                }
                try {
                    java.lang.reflect.Field sf = findField(frag.getClass(), "mSurfaceInfo");
                    if (sf != null) {
                        sf.setAccessible(true);
                        Object info = sf.get(frag);
                        if (info != null) {
                            java.lang.reflect.Field vf = findField(info.getClass(), "surfaceView");
                            if (vf != null) {
                                vf.setAccessible(true);
                                Object surface = vf.get(info);
                                if (surface instanceof View) {
                                    View sv = (View) surface;
                                    if (sv.getVisibility() != View.VISIBLE) {
                                        sv.setVisibility(View.VISIBLE);
                                        diag("surface forced visible");
                                    }
                                }
                                if (surface != null) {
                                    java.lang.reflect.Method m = surface.getClass()
                                            .getMethod("setBlackPreview", boolean.class);
                                    m.invoke(surface, Boolean.FALSE);
                                }
                            }
                        }
                    }
                } catch (Throwable ignore) {
                }
            }
        });
    }

    private void hideNoCameraViewDirect(Object frag) {
        try {
            java.lang.reflect.Field f = findField(frag.getClass(), "mNoCameraView");
            if (f == null) {
                return;
            }
            f.setAccessible(true);
            Object v = f.get(frag);
            if (v instanceof View) {
                ((View) v).setVisibility(View.GONE);
            }
        } catch (Throwable ignore) {
        }
    }

    private void startWatchdog() {
        if (mWatchdogPosted) {
            return;
        }
        mWatchdogPosted = true;
        final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    tickWatchdog();
                } catch (Throwable t) {
                    Log.w(TAG, "watchdog", t);
                }
                handler.postDelayed(this, 1000L);
            }
        }, 1500L);
    }

    private void tickWatchdog() {
        // Keep the surface usable even while no frames arrive: Sony shows its
        // "no signal" layer by making the SurfaceView INVISIBLE, which destroys
        // the Surface our camera is attached to, so waiting for frames here
        // would deadlock until the app is sent to background and back.
        if (isUvcAttached(mActivity)) {
            enforcePreviewVisible();
        }
        if (!mOpened || mCamera == null || mStarting) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (mLastFrameMs == 0L) {
            mLastFrameMs = now;
            return;
        }
        long idle = now - mLastFrameMs;
        if (idle < 2500L || mRestartAttempts >= 6) {
            return;
        }
        mRestartAttempts++;
        diag("watchdog restart #" + mRestartAttempts + " idle=" + idle + "ms");
        closeCameraOnly();
        ensurePreview();
        mLastFrameMs = android.os.SystemClock.elapsedRealtime();
    }

    /** Called when Sony closes the camera (background, settings, ...). */
    public static void pausePreview() {
        try {
            UvcRecorder.stop();
        } catch (Throwable ignore) {
        }
        synchronized (UvcPreviewBridge.class) {
            if (sInstance != null) {
                sInstance.closeCameraOnly();
            }
        }
    }

    private void closeCameraOnly() {
        Log.i(TAG, "closeCameraOnly");
        try {
            if (mCamera != null) {
                mCamera.stopPreview();
                mCamera.destroy();
            }
        } catch (Throwable t) {
            Log.w(TAG, "closeCameraOnly", t);
        }
        mCamera = null;
        mOpened = false;
        mStarting = false;
    }

    private final SurfaceHolder.Callback mHolderCallback = new SurfaceHolder.Callback() {
        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            Log.i(TAG, "surfaceCreated");
            diag("surfaceCreated opened=" + mOpened);
            if (mOpened) {
                // The old Surface is gone; a fresh one means we must re-attach.
                closeCameraOnly();
            }
            ensurePreview();
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            Log.i(TAG, "surfaceDestroyed");
            diag("surfaceDestroyed opened=" + mOpened);
            closeCameraOnly();
        }
    };

    private final USBMonitor.OnDeviceConnectListener mListener = new USBMonitor.OnDeviceConnectListener() {
        @Override
        public void onAttach(UsbDevice device) {
            Log.i(TAG, "onAttach " + device);
            if (!looksLikeUvc(device)) {
                return;
            }
            mRestartAttempts = 0;
            mLastFrameMs = 0;
            if (mMonitor.hasPermission(device)) {
                openDevice(device);
            } else {
                toast("请允许 USB 权限");
                mMonitor.requestPermission(device);
            }
        }

        @Override
        public void onDetach(UsbDevice device) {
            Log.i(TAG, "onDetach " + device);
            diag("usb detached");
            mLastFrameMs = 0;
            mOverlayCleared = false;
            mLastUiCheckMs = 0L;
            closeCameraOnly();
            setNoCameraUi(true);
        }

        @Override
        public void onConnect(UsbDevice device, USBMonitor.UsbControlBlock ctrlBlock, boolean createNew) {
            Log.i(TAG, "onConnect " + device + " createNew=" + createNew);
            openWithBlock(ctrlBlock);
        }

        @Override
        public void onDisconnect(UsbDevice device, USBMonitor.UsbControlBlock ctrlBlock) {
            Log.i(TAG, "onDisconnect " + device);
            mOpened = false;
            if (mCamera != null) {
                try {
                    mCamera.stopPreview();
                } catch (Throwable ignore) {
                }
            }
        }

        @Override
        public void onCancel(UsbDevice device) {
            Log.i(TAG, "onCancel " + device);
        }
    };

    private void openDevice(UsbDevice device) {
        try {
            USBMonitor.UsbControlBlock block = mMonitor.openDevice(device);
            openWithBlock(block);
        } catch (Throwable t) {
            Log.e(TAG, "openDevice failed", t);
        }
    }

    private void openWithBlock(final USBMonitor.UsbControlBlock block) {
        mActivity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                doOpen(block);
            }
        });
    }

    private void doOpen(USBMonitor.UsbControlBlock block) {
        if (mOpened || mStarting) {
            return;
        }
        mStarting = true;
        try {
            Log.i(TAG, "doOpen");
            mCamera = new UVCCamera();
            mCamera.open(block);
            mOpened = true;
            mOpenRetry = 0;
            // native 侧刚连上时查询能力不稳定，等一会儿再配置
            mSurfaceView.postDelayed(new Runnable() {
                @Override
                public void run() {
                    startPreviewNow();
                }
            }, 600L);
        } catch (Throwable t) {
            Log.e(TAG, "doOpen failed", t);
            mStarting = false;
            scheduleRetry();
        }
    }

    private void scheduleRetry() {
        if (mOpenRetry >= 4) {
            return;
        }
        mOpenRetry++;
        Log.i(TAG, "retry open #" + mOpenRetry);
        mSurfaceView.postDelayed(new Runnable() {
            @Override
            public void run() {
                ensurePreview();
            }
        }, 600L);
    }

    private int[] pickSize() {
        int[][] candidates = new int[][]{{1920, 1080}, {1280, 720}, {640, 480}};
        try {
            List<Size> list = mCamera.getSupportedSizeList();
            if (list != null && !list.isEmpty()) {
                for (int[] want : candidates) {
                    for (Size s : list) {
                        if (s.width == want[0] && s.height == want[1]) {
                            return want;
                        }
                    }
                }
                Size biggest = null;
                for (Size s : list) {
                    if (s.width <= 1920 && s.height <= 1080 && (biggest == null || s.width > biggest.width)) {
                        biggest = s;
                    }
                }
                if (biggest != null) {
                    return new int[]{biggest.width, biggest.height};
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "pickSize", t);
        }
        return candidates[0];
    }

    private void startPreviewNow() {
        mStarting = false;
        try {
            int[] size = pickSize();
            boolean ok = false;
            try {
                mCamera.setPreviewSize(size[0], size[1], UVCCamera.FRAME_FORMAT_MJPEG);
                ok = true;
            } catch (Throwable t) {
                Log.w(TAG, "setPreviewSize " + size[0] + "x" + size[1] + " failed", t);
            }
            if (!ok) {
                mCamera.setPreviewSize(640, 480, UVCCamera.FRAME_FORMAT_MJPEG);
                size = new int[]{640, 480};
            }
            mWidth = size[0];
            mHeight = size[1];
            applySonyPreviewSize(mWidth, mHeight);
            applySurfaceSize(mWidth, mHeight);
            waitSurfaceAndStart(0);
        } catch (Throwable t) {
            Log.e(TAG, "startPreviewNow failed", t);
        }
    }

    private void waitSurfaceAndStart(final int attempt) {
        if (mCamera == null) {
            return;
        }
        boolean valid = false;
        try {
            valid = mHolder.getSurface() != null && mHolder.getSurface().isValid();
        } catch (Throwable ignore) {
        }
        if (!valid) {
            if (attempt < 15) {
                mSurfaceView.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        waitSurfaceAndStart(attempt + 1);
                    }
                }, 200L);
            } else {
                Log.w(TAG, "surface never became valid");
            }
            return;
        }
        try {
            mCamera.setPreviewDisplay(mHolder);
            mCamera.startPreview();
            Log.i(TAG, "preview started " + mWidth + "x" + mHeight);
            diag("preview started " + mWidth + "x" + mHeight);
            setNoCameraUi(false);
            mLastFrameMs = android.os.SystemClock.elapsedRealtime();
            mRestartAttempts = 0;
            toast("UVC 预览已启动 " + mWidth + "x" + mHeight);
            UvcRecorder.setCamera(mCamera, mWidth, mHeight);
            try {
                mCamera.setFrameCallback(mFrameDispatcher, 5);
            } catch (Throwable t) {
                Log.w(TAG, "setFrameCallback", t);
            }
            applySonyCameraState();
            setupAnalysisFeed();
        } catch (Throwable t) {
            Log.e(TAG, "startPreview failed", t);
        }
    }

    /**
     * All UVC frames arrive here; they are fanned out to the recorder and to
     * Sony's analysis pipeline so zebra / false colour / waveform work.
     */
    private final com.jiangdg.uvc.IFrameCallback mFrameDispatcher = new com.jiangdg.uvc.IFrameCallback() {
        @Override
        public void onFrame(java.nio.ByteBuffer frame) {
            mLastFrameMs = android.os.SystemClock.elapsedRealtime();
            if (mRestartAttempts != 0) {
                mRestartAttempts = 0;
            }
            if (!mOverlayCleared) {
                mOverlayCleared = true;
                diag("first frame, hiding no-camera overlay");
                setNoCameraUi(false);
            }
            enforcePreviewVisible();
            try {
                UvcRecorder.onFrame(frame.duplicate());
            } catch (Throwable ignore) {
            }
            try {
                if (UvcStreamer.isStreaming()) {
                    UvcStreamer.onFrame(frame.duplicate());
                }
            } catch (Throwable ignore) {
            }
            try {
                feedAnalysis(frame.duplicate());
            } catch (Throwable ignore) {
            }
        }
    };

    private void setupAnalysisFeed() {
        try {
            java.lang.reflect.Field f = findField(mFragment.getClass(), "mImageReaderController");
            if (f == null) {
                return;
            }
            f.setAccessible(true);
            Object ctrl = f.get(mFragment);
            if (ctrl == null) {
                return;
            }
            Method gs = ctrl.getClass().getMethod("getSurface");
            android.view.Surface target = (android.view.Surface) gs.invoke(ctrl);
            if (target == null || !target.isValid()) {
                Log.w(TAG, "analysis surface not ready");
                diag("analysis surface not ready");
                return;
            }
            if (mFeedWriter != null) {
                try {
                    mFeedWriter.close();
                } catch (Throwable ignore) {
                }
            }
            mFeedWriter = android.media.ImageWriter.newInstance(target, 2);
            Log.i(TAG, "analysis feed ready " + mWidth + "x" + mHeight);
            diag("analysis feed ready " + mWidth + "x" + mHeight);
        } catch (Throwable t) {
            Log.w(TAG, "setupAnalysisFeed", t);
        }
    }

    private void feedAnalysis(java.nio.ByteBuffer frame) {
        android.media.ImageWriter writer = mFeedWriter;
        if (writer == null) {
            return;
        }
        int ySize = mWidth * mHeight;
        int need = ySize + ySize / 2;
        frame.rewind();
        if (frame.remaining() < need) {
            return;
        }
        if (mFeedBuf == null || mFeedBuf.length < need) {
            mFeedBuf = new byte[need];
        }
        frame.get(mFeedBuf, 0, need);
        android.media.Image img = null;
        try {
            img = writer.dequeueInputImage();
            if (img == null) {
                if (!mFeedWarned) {
                    mFeedWarned = true;
                    diag("dequeueInputImage returned null");
                }
                return;
            }
            if (img.getWidth() != mWidth || img.getHeight() != mHeight) {
                if (!mFeedWarned) {
                    mFeedWarned = true;
                    Log.w(TAG, "analysis size mismatch img=" + img.getWidth() + "x"
                            + img.getHeight() + " uvc=" + mWidth + "x" + mHeight);
                    diag("analysis size mismatch img=" + img.getWidth() + "x"
                            + img.getHeight() + " uvc=" + mWidth + "x" + mHeight);
                }
                return;
            }
            android.media.Image.Plane[] p = img.getPlanes();
            if (!mFeedWarned) {
                mFeedWarned = true;
                diag("plane layout yRow=" + p[0].getRowStride() + " uRow=" + p[1].getRowStride()
                        + " uPix=" + p[1].getPixelStride() + " vPix=" + p[2].getPixelStride());
            }
            java.nio.ByteBuffer yb = p[0].getBuffer();
            int yRow = p[0].getRowStride();
            for (int r = 0; r < mHeight; r++) {
                int dst = r * yRow;
                int n = Math.min(mWidth, yb.capacity() - dst);
                if (n <= 0) {
                    break;
                }
                yb.position(dst);
                yb.put(mFeedBuf, r * mWidth, n);
            }
            java.nio.ByteBuffer ub = p[1].getBuffer();
            java.nio.ByteBuffer vb = p[2].getBuffer();
            int uPix = p[1].getPixelStride();
            int uRow = p[1].getRowStride();
            int vRow = p[2].getRowStride();
            int cw = mWidth / 2;
            int ch = mHeight / 2;
            if (uPix == 2) {
                for (int r = 0; r < ch; r++) {
                    int dst = r * uRow;
                    int n = Math.min(mWidth, ub.capacity() - dst);
                    if (n <= 0) {
                        break;
                    }
                    ub.position(dst);
                    ub.put(mFeedBuf, ySize + r * mWidth, n);
                }
            } else {
                byte[] ur = new byte[cw];
                byte[] vr = new byte[cw];
                for (int r = 0; r < ch; r++) {
                    int src = ySize + r * mWidth;
                    for (int c = 0; c < cw; c++) {
                        ur[c] = mFeedBuf[src + c * 2];
                        vr[c] = mFeedBuf[src + c * 2 + 1];
                    }
                    int ud = r * uRow;
                    int un = Math.min(cw, ub.capacity() - ud);
                    if (un > 0) {
                        ub.position(ud);
                        ub.put(ur, 0, un);
                    }
                    int vd = r * vRow;
                    int vn = Math.min(cw, vb.capacity() - vd);
                    if (vn > 0) {
                        vb.position(vd);
                        vb.put(vr, 0, vn);
                    }
                }
            }
            writer.queueInputImage(img);
            if (!mFeedOk) {
                mFeedOk = true;
                diag("first analysis frame fed");
            }
            img = null;
        } catch (Throwable t) {
            if (!mFeedWarned) {
                mFeedWarned = true;
                Log.w(TAG, "feedAnalysis", t);
                diag("feed err: " + t);
            }
        } finally {
            if (img != null) {
                try {
                    img.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    /**
     * Makes Sony's UI believe a camera was opened so its own record button,
     * state machine and storage handling keep working on top of the UVC stream.
     */
    private void applySonyCameraState() {
        if (mFragment == null) {
            return;
        }
        Class<?> frag = mFragment.getClass();
        try {
            Class<?> kind = Class.forName("com.sonymobile.extmonitorapp.connection.ConnectionController$CameraKind");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object uvc = Enum.valueOf((Class<Enum>) kind, "UVC");
            setField(frag, "mCameraKind", uvc);
        } catch (Throwable t) {
            Log.w(TAG, "set mCameraKind", t);
        }
        try {
            Class<?> capCls = Class.forName("com.sonymobile.extmonitorapp.uvc.UvcCapability");
            android.hardware.camera2.CameraManager cm =
                    (android.hardware.camera2.CameraManager) mActivity.getSystemService(Context.CAMERA_SERVICE);
            String baseId = "0";
            try {
                String[] ids = cm.getCameraIdList();
                if (ids != null && ids.length > 0) {
                    baseId = ids[0];
                }
            } catch (Throwable ignore) {
            }
            Object cap = capCls
                    .getConstructor(Context.class, android.hardware.camera2.CameraManager.class,
                            String.class, int.class, int.class, int.class)
                    .newInstance(mActivity, cm, baseId, mWidth, mHeight, 30);
            setField(frag, "mCapability", cap);
            Log.i(TAG, "mCapability set (baseId=" + baseId + ")");
        } catch (Throwable t) {
            Log.w(TAG, "set mCapability", t);
        }
        try {
            java.lang.reflect.Field si = findField(frag, "mSurfaceInfo");
            if (si != null) {
                si.setAccessible(true);
                Object info = si.get(mFragment);
                Class<?> ic = info.getClass();
                android.util.Size sz = new android.util.Size(mWidth, mHeight);
                java.lang.reflect.Field ps = findField(ic, "previewSize");
                if (ps != null) {
                    ps.setAccessible(true);
                    ps.set(info, sz);
                }
                java.lang.reflect.Field zs = findField(ic, "zoomPreviewSize");
                if (zs != null) {
                    zs.setAccessible(true);
                    zs.set(info, sz);
                }
                java.lang.reflect.Field pf = findField(ic, "previewFps");
                if (pf != null) {
                    pf.setAccessible(true);
                    pf.set(info, new android.util.Range<Integer>(30, 30));
                }
                Log.i(TAG, "mSurfaceInfo previewSize=" + sz);
            }
        } catch (Throwable t) {
            Log.w(TAG, "set SurfaceInfo", t);
        }
        try {
            Method m = findMethod(frag, "onCameraOpened", String.class);
            if (m != null) {
                m.setAccessible(true);
                m.invoke(mFragment, "uvc");
                Log.i(TAG, "onCameraOpened invoked");
            }
        } catch (Throwable t) {
            Log.w(TAG, "onCameraOpened", t);
        }
        try {
            Method m = findMethod(frag, "onOpenCameraCompleted");
            if (m != null) {
                m.setAccessible(true);
                m.invoke(mFragment);
                Log.i(TAG, "onOpenCameraCompleted invoked");
            }
        } catch (Throwable t) {
            Log.w(TAG, "onOpenCameraCompleted", t);
        }
        setField(frag, "mIsCameraConnected", Boolean.TRUE);
        diag("mIsCameraConnected forced true");
        setField(frag, "mIsCameraOpened", Boolean.TRUE);
        try {
            java.lang.reflect.Field p = findField(frag, "mRecordingParams");
            if (p != null) {
                p.setAccessible(true);
                if (p.get(mFragment) == null) {
                    Log.w(TAG, "mRecordingParams still null - recording may fail");
                } else {
                    Log.i(TAG, "mRecordingParams ready");
                }
            }
        } catch (Throwable ignore) {
        }
    }

    private static java.lang.reflect.Field findField(Class<?> c, String name) {
        while (c != null) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> c, String name, Class<?>... params) {
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException e) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private void setField(Class<?> c, String name, Object value) {
        try {
            java.lang.reflect.Field f = findField(c, name);
            if (f != null) {
                f.setAccessible(true);
                f.set(mFragment, value);
            } else {
                Log.w(TAG, "field not found: " + name);
            }
        } catch (Throwable t) {
            Log.w(TAG, "setField " + name, t);
        }
    }

    /**
     * In Camera2 mode Sony itself calls MonitorProFragmentBase#setPreviewSize(),
     * which initialises the surface size, the zoom controller and the image
     * reader. Without it ZoomController#getVisiblePreviewSize() NPEs on the
     * first tap, so replicate that call here.
     */
    private void applySonyPreviewSize(int width, int height) {
        if (mFragment == null) {
            return;
        }
        try {
            Method m = findMethod(mFragment.getClass(), "setPreviewSize", android.util.Size.class);
            if (m == null) {
                Log.w(TAG, "setPreviewSize not found");
                return;
            }
            m.setAccessible(true);
            m.invoke(mFragment, new android.util.Size(width, height));
            Log.i(TAG, "sony setPreviewSize applied " + width + "x" + height);
        } catch (Throwable t) {
            Log.w(TAG, "applySonyPreviewSize failed", t);
        }
    }

    private void applySurfaceSize(int width, int height) {
        try {
            mHolder.setFixedSize(width, height);
        } catch (Throwable t) {
            Log.w(TAG, "setFixedSize", t);
        }
        try {
            Method m = mSurfaceView.getClass().getMethod("setAspectRatio", int.class, int.class);
            m.invoke(mSurfaceView, width, height);
        } catch (Throwable ignore) {
        }
    }

    public void stop() {
        try {
            if (mCamera != null) {
                mCamera.stopPreview();
                mCamera.destroy();
                mCamera = null;
            }
        } catch (Throwable t) {
            Log.w(TAG, "stop", t);
        }
        try {
            if (mMonitor != null) {
                mMonitor.unregister();
                mMonitor.destroy();
                mMonitor = null;
            }
        } catch (Throwable t) {
            Log.w(TAG, "stop monitor", t);
        }
        mOpened = false;
        mStarting = false;
    }

    // ------------------------------------------------------------------
    // diagnostics
    // ------------------------------------------------------------------

    private void toast(final String msg) {
        try {
            mActivity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(mActivity, msg, Toast.LENGTH_SHORT).show();
                }
            });
        } catch (Throwable ignore) {
        }
    }

    public static int getPreviewWidth() {
        return sInstance != null ? sInstance.mWidth : 1920;
    }

    public static int getPreviewHeight() {
        return sInstance != null ? sInstance.mHeight : 1080;
    }

    static void diag(String msg) {
        Log.i(TAG, "DIAG " + msg);
        if (sAppContext == null) {
            return;
        }
        try {
            java.io.File dir = sAppContext.getExternalFilesDir(null);
            if (dir == null) {
                dir = sAppContext.getFilesDir();
            }
            java.io.File file = new java.io.File(dir, "uvc_diag.txt");
            java.io.FileWriter w = new java.io.FileWriter(file, true);
            w.write(new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date()) + "  " + msg + "\n");
            w.close();
        } catch (Throwable ignore) {
        }
    }

    private static void installCrashHandler() {
        if (sCrashHandlerInstalled) {
            return;
        }
        sCrashHandlerInstalled = true;
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable throwable) {
                writeLog("CRASH thread=" + thread.getName(), throwable);
                if (previous != null) {
                    previous.uncaughtException(thread, throwable);
                }
            }
        });
    }

    /** Called from patched UI entry points so a bad click can never kill the app. */
    public static void logCaught(String where, Throwable throwable) {
        Log.e(TAG, "caught in " + where, throwable);
        writeLog("CAUGHT " + where, throwable);
    }

    private static void writeLog(String header, Throwable throwable) {
        if (sAppContext == null) {
            return;
        }
        PrintWriter pw = null;
        try {
            File dir = sAppContext.getExternalFilesDir(null);
            if (dir == null) {
                dir = sAppContext.getFilesDir();
            }
            File file = new File(dir, "uvc_crash.txt");
            pw = new PrintWriter(new FileWriter(file, true));
            String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            pw.println("======== " + time + " " + header);
            throwable.printStackTrace(pw);
            pw.println();
            pw.flush();
            Log.i(TAG, "log written to " + file.getAbsolutePath());
        } catch (Throwable ignore) {
        } finally {
            if (pw != null) {
                pw.close();
            }
        }
    }
}
