package com.sonymobile.extmonitorapp.uvc;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioDeviceInfo;
import android.media.MediaRecorder;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import com.jiangdg.uvc.UVCCamera;

import java.io.FileDescriptor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/**
 * Records the live UVC stream (video) plus the PCM that Sony's own AudioPlayer
 * already captures from the USB/UAC device. Tapping Sony's buffer guarantees
 * the recorded sound matches what the user hears in the monitor.
 */
public final class UvcRecorder {
    private static final String TAG = "UvcRecorder";
    private static final Object LOCK = new Object();
    private static final Object MUX_LOCK = new Object();
    // JNI UVCPreview.h: PIXEL_FORMAT_NV21 = 5; PIXEL_FORMAT_YUV(1) is raw YUYV.
    private static final int UVC_PIXEL_FORMAT_NV21 = 5;

    private static UVCCamera sCamera;
    private static int sWidth = 1920;
    private static int sHeight = 1080;

    private static MediaCodec sEncoder;
    private static MediaMuxer sMuxer;
    private static boolean sMuxerStarted;
    private static boolean sVideoFormatSet;
    private static boolean sAudioFormatSet;
    private static int sVideoTrack = -1;
    private static int sAudioTrack = -1;

    private static volatile boolean sRecording;
    private static long sStartNs;
    private static byte[] sFrameBuf;
    private static volatile Object sListener;
    private static boolean sLoggedSize;

    private static MediaCodec sAudioEncoder;
    private static int sSampleRate = 48000;
    private static int sChannels = 2;
    private static int sAudioBitrate = 256000;
    private static boolean sAudioPcmSeen;
    private static int sPcmSource;
    private static int sAudioSamples;
    private static final int[] sTapCalls = new int[10];
    private static int sNoRecordCount;
    private static android.content.Context sContext;
    private static AudioRecord sAudioRecord;
    private static Thread sAudioThread;
    private static boolean sDirectAudioOk;

    private UvcRecorder() {
    }

    public static void setCamera(UVCCamera camera, int width, int height) {
        synchronized (LOCK) {
            sCamera = camera;
            sWidth = width;
            sHeight = height;
        }
    }

    public static void setAudioParams(int bitrate, int sampleRate, boolean stereo) {
        sSampleRate = Math.max(sampleRate > 0 ? sampleRate : 48000, 48000);
        sChannels = stereo ? 2 : 1;
        int want = stereo ? 256000 : 128000;
        sAudioBitrate = Math.max(bitrate > 0 ? bitrate : want, want);
        Log.i(TAG, "audio params " + sSampleRate + "Hz " + sChannels + "ch " + sAudioBitrate);
    }

    public static void setContext(android.content.Context c) {
        if (c != null) {
            sContext = c.getApplicationContext();
        }
    }

    public static boolean isRecording() {
        return sRecording;
    }

    public static void start(FileDescriptor fd, Object listener) {
        synchronized (LOCK) {
            if (sRecording) {
                return;
            }
            if (fd == null || sCamera == null) {
                Log.w(TAG, "start: fd/camera null");
                notify(listener, "STARTED");
                notify(listener, "STOPPED");
                return;
            }
            try {
                int w = sWidth;
                int h = sHeight;
                if (w < 320 || h < 240) {
                    w = 640;
                    h = 480;
                }
                MediaFormat fmt = MediaFormat.createVideoFormat("video/avc", w, h);
                fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar);
                fmt.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(8_000_000, w * h * 4));
                fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
                fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

                sEncoder = MediaCodec.createEncoderByType("video/avc");
                sEncoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                sEncoder.start();

                sMuxer = new MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                sVideoTrack = -1;
                sAudioTrack = -1;
                sMuxerStarted = false;
                sVideoFormatSet = false;
                sAudioFormatSet = false;
                sAudioPcmSeen = false;
                sPcmSource = 0;
                sAudioSamples = 0;
                sListener = listener;
                sStartNs = System.nanoTime();
                sWidth = w;
                sHeight = h;
                sRecording = true;

                Log.i(TAG, "recording started " + w + "x" + h);
                notify(listener, "STARTED");

                final Object cb = listener;
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        new Runnable() {
                            @Override
                            public void run() {
                                if (sRecording) {
                                    notifyMinDuration(cb);
                                }
                            }
                        }, 1000L);

                startAudioEncoder();
            } catch (Throwable t) {
                Log.e(TAG, "start failed", t);
                cleanup();
                sRecording = false;
                notify(listener, "STARTED");
                notify(listener, "STOPPED");
            }
        }
    }

    public static void stop() {
        if (!sRecording) {
            return;
        }
        sRecording = false;
        try {
            Thread.sleep(80L);
        } catch (InterruptedException ignore) {
        }
        stopDirectAudio();
        synchronized (LOCK) {
            try {
                if (sEncoder != null) {
                    int idx = sEncoder.dequeueInputBuffer(10000);
                    if (idx >= 0) {
                        long pts = (System.nanoTime() - sStartNs) / 1000L;
                        sEncoder.queueInputBuffer(idx, 0, 0, pts,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    }
                    drainVideo(true);
                }
                if (sAudioEncoder != null) {
                    int idx = sAudioEncoder.dequeueInputBuffer(10000);
                    if (idx >= 0) {
                        long pts = (System.nanoTime() - sStartNs) / 1000L;
                        sAudioEncoder.queueInputBuffer(idx, 0, 0, pts,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    }
                    drainAudio(true);
                    sAudioEncoder.stop();
                    sAudioEncoder.release();
                }
            } catch (Throwable t) {
                Log.w(TAG, "stop", t);
            }
            sAudioEncoder = null;
            cleanup();
        }
        Log.i(TAG, "recording stopped");
        notify(sListener, "STOPPED");
        sListener = null;
    }

    // ------------------------------------------------------------- video

    /** Called from the bridge's single UVCCamera frame callback. */
    public static void onFrame(ByteBuffer frame) {
        if (!sRecording) {
            return;
        }
        encode(frame);
    }

    private static void encode(ByteBuffer frame) {
        synchronized (LOCK) {
            if (!sRecording || sEncoder == null) {
                return;
            }
            try {
                int ySize = sWidth * sHeight;
                int need = ySize + ySize / 2;
                frame.rewind();
                if (frame.remaining() < need) {
                    return;
                }
                if (!sLoggedSize) {
                    sLoggedSize = true;
                    Log.i(TAG, "frame bytes=" + frame.remaining() + " expected=" + need
                            + " size=" + sWidth + "x" + sHeight);
                }
                if (sFrameBuf == null || sFrameBuf.length < need) {
                    sFrameBuf = new byte[need];
                }
                frame.get(sFrameBuf, 0, need);

                int idx = sEncoder.dequeueInputBuffer(10000);
                if (idx < 0) {
                    return;
                }
                ByteBuffer in = sEncoder.getInputBuffer(idx);
                in.clear();
                in.put(sFrameBuf, 0, need);
                long pts = (System.nanoTime() - sStartNs) / 1000L;
                sEncoder.queueInputBuffer(idx, 0, need, pts, 0);
                drainVideo(false);
            } catch (Throwable t) {
                Log.w(TAG, "encode", t);
            }
        }
    }

    private static void drainVideo(boolean eos) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int idle = 0;
        while (true) {
            int idx = sEncoder.dequeueOutputBuffer(info, 10000);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!eos) {
                    return;
                }
                if (++idle > 100) {
                    return;
                }
                continue;
            }
            idle = 0;
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                setVideoFormat(sEncoder.getOutputFormat());
                continue;
            }
            if (idx < 0) {
                continue;
            }
            ByteBuffer out = sEncoder.getOutputBuffer(idx);
            if (out != null && info.size > 0
                    && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                writeSample(true, out, info);
            }
            sEncoder.releaseOutputBuffer(idx, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                return;
            }
        }
    }

    // ------------------------------------------------------------- audio

    /** PCM tapped from Sony's AudioPlayer (same source as the monitor). */
    public static void onPcmBuffer(ByteBuffer buf, int count, int source) {
        if (buf == null || count <= 0) {
            return;
        }
        if (UvcStreamer.isStreaming()) {
            UvcStreamer.onPcm(buf, count);
        }
        if (!sRecording) {
            return;
        }
        if (!hasSignal(buf, count)) {
            return;
        }
        if (!claimSource(source)) {
            return;
        }
        synchronized (LOCK) {
            if (!sRecording || sAudioEncoder == null) {
                return;
            }
            try {
                if (!sAudioPcmSeen) {
                    sAudioPcmSeen = true;
                    int start0 = pcmStart(buf, count);
                    int end0 = pcmEnd(buf, count);
                    long sum = 0;
                    int nz = 0;
                    for (int i = start0; i < end0; i++) {
                        byte b = buf.get(i);
                        sum += b;
                        if (b != 0) {
                            nz++;
                        }
                    }
                    Log.i(TAG, "first PCM buffer src=" + source + " bytes=" + count
                            + " pos=" + buf.position() + " range=" + start0 + ".." + end0);
                    UvcPreviewBridge.diag("first PCM buffer src=" + source + " bytes=" + count
                            + " pos=" + buf.position() + " range=" + start0 + ".." + end0
                            + " sum=" + sum + " nonzero=" + nz + "/" + (end0 - start0));
                }
                int start = pcmStart(buf, count);
                int end = pcmEnd(buf, count);
                int idx = sAudioEncoder.dequeueInputBuffer(10000);
                if (idx < 0) {
                    return;
                }
                ByteBuffer in = sAudioEncoder.getInputBuffer(idx);
                in.clear();
                ByteBuffer dup = buf.duplicate();
                dup.position(start);
                dup.limit(end);
                in.put(dup);
                int n = end - start;
                long pts = (System.nanoTime() - sStartNs) / 1000L;
                sAudioEncoder.queueInputBuffer(idx, 0, n, pts, 0);
                drainAudio(false);
            } catch (Throwable t) {
                Log.w(TAG, "onPcmBuffer", t);
            }
        }
    }

    /** PCM tapped from pedro's MicrophoneManager (byte[] variant). */
    public static void onPcmArray(byte[] buf, int offset, int count, int source) {
        if (!sRecording || count <= 0 || buf == null) {
            return;
        }
        if (!hasSignal(buf, offset, count)) {
            return;
        }
        if (!claimSource(source)) {
            return;
        }
        synchronized (LOCK) {
            if (!sRecording || sAudioEncoder == null) {
                return;
            }
            try {
                if (!sAudioPcmSeen) {
                    sAudioPcmSeen = true;
                    long sum = 0;
                    int nz = 0;
                    for (int i = offset; i < offset + count && i < buf.length; i++) {
                        sum += buf[i];
                        if (buf[i] != 0) {
                            nz++;
                        }
                    }
                    Log.i(TAG, "first PCM array src=" + source + " bytes=" + count);
                    UvcPreviewBridge.diag("first PCM array src=" + source + " bytes=" + count
                            + " sum=" + sum + " nonzero=" + nz + "/" + count);
                }
                int idx = sAudioEncoder.dequeueInputBuffer(10000);
                if (idx < 0) {
                    return;
                }
                ByteBuffer in = sAudioEncoder.getInputBuffer(idx);
                in.clear();
                in.put(buf, offset, Math.min(count, in.remaining()));
                long pts = (System.nanoTime() - sStartNs) / 1000L;
                sAudioEncoder.queueInputBuffer(idx, 0, count, pts, 0);
                drainAudio(false);
            } catch (Throwable t) {
                Log.w(TAG, "onPcmArray", t);
            }
        }
    }

    public static void onPcmBufferPlayer(ByteBuffer buf, int count) {
        sTapCalls[1]++;
        if (sTapCalls[1] == 1) {
            UvcPreviewBridge.diag("tap#1 AudioPlayer.read size=" + count);
        } else if (sTapCalls[1] % 300 == 0) {
            UvcPreviewBridge.diag("tap#1 calls=" + sTapCalls[1] + " size=" + count);
        }
        onPcmBuffer(buf, count, 1);
    }

    /** Tap on Camera2Base.inputPCMData(Frame) - the last stop before the encoder. */
    public static void onCamera2Pcm(byte[] data, int offset, int size) {
        sTapCalls[2]++;
        if (sTapCalls[2] == 1) {
            UvcPreviewBridge.diag("tap#2 inputPCMData size=" + size + " off=" + offset);
        } else if (sTapCalls[2] % 300 == 0) {
            UvcPreviewBridge.diag("tap#2 calls=" + sTapCalls[2] + " size=" + size);
        }
        queuePcm(data, offset, size, 2);
    }

    /** Probe: is Sony's mic path muted because it thinks the camera is gone? */
    public static void probeNoRecord(boolean muted, boolean noSignal, int size) {
        sNoRecordCount++;
        if (sNoRecordCount <= 3 || sNoRecordCount % 300 == 0) {
            UvcPreviewBridge.diag("NoRecord.write n=" + sNoRecordCount
                    + " muted=" + muted + " noSignal=" + noSignal + " size=" + size);
        }
    }

    public static void onPcmArrayMic(byte[] buf, int offset, int count) {
        sTapCalls[4]++;
        onPcmArray(buf, offset, count, 4);
    }

    public static void onPcmBufferManual(ByteBuffer buf, int count) {
        sTapCalls[5]++;
        onPcmBuffer(buf, count, 5);
    }

    /**
     * Sony rewinds the capture buffer before read() and its AudioRecord may leave
     * position at 0 afterwards, so the payload always starts at offset 0 while
     * `count` tells us how much is valid.
     */
    private static int pcmStart(ByteBuffer buf, int count) {
        int pos = buf.position();
        return pos >= count ? pos - count : 0;
    }

    private static int pcmEnd(ByteBuffer buf, int count) {
        int pos = buf.position();
        if (pos >= count) {
            return pos;
        }
        return Math.min(count, buf.capacity());
    }

    public static int pcmStartPublic(ByteBuffer buf, int count) {
        return pcmStart(buf, count);
    }

    public static int pcmEndPublic(ByteBuffer buf, int count) {
        return pcmEnd(buf, count);
    }

    private static boolean hasSignal(ByteBuffer buf, int count) {
        try {
            int start = pcmStart(buf, count);
            int end = pcmEnd(buf, count);
            int n = Math.min(256, end - start);
            for (int i = 0; i < n; i++) {
                if (buf.get(start + i) != 0) {
                    return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    private static boolean hasSignal(byte[] buf, int offset, int count) {
        try {
            int n = Math.min(256, count);
            for (int i = 0; i < n; i++) {
                if (buf[offset + i] != 0) {
                    return true;
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    private static boolean claimSource(int source) {
        if (sPcmSource == 0) {
            sPcmSource = source;
            UvcPreviewBridge.diag("pcm source claimed=" + source);
            return true;
        }
        return sPcmSource == source;
    }

    private static void startAudioEncoder() {
        try {
            MediaFormat af = MediaFormat.createAudioFormat("audio/mp4a-latm", sSampleRate, sChannels);
            af.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            af.setInteger(MediaFormat.KEY_BIT_RATE, sAudioBitrate);
            af.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            sAudioEncoder = MediaCodec.createEncoderByType("audio/mp4a-latm");
            sAudioEncoder.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            sAudioEncoder.start();
            Log.i(TAG, "audio encoder started");
            // Prefer the PCM Sony already captured for its monitor output: opening a
            // second AudioRecord on the same UAC device re-routes the audio path and
            // degrades quality for BOTH monitoring and recording. Only fall back to
            // our own capture if Sony's buffer never delivers real samples.
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    new Runnable() {
                        @Override
                        public void run() {
                            if (!sRecording) {
                                return;
                            }
                            if (sPcmSource == 0) {
                                UvcPreviewBridge.diag("no PCM from Sony, starting direct capture");
                                startDirectAudio();
                            } else if (sPcmSource == 1) {
                                UvcPreviewBridge.diag("recording Sony monitor PCM (src=1)");
                            }
                        }
                    }, 800L);
        } catch (Throwable t) {
            Log.e(TAG, "startAudioEncoder failed", t);
            setAudioFormat(null);
        }
    }

    /**
     * Captures the USB/UAC input ourselves. Sony's monitor playback does not
     * expose usable PCM to us, so this is the only reliable source.
     */
    private static void startDirectAudio() {
        try {
            int channelMask = sChannels == 2
                    ? AudioFormat.CHANNEL_IN_STEREO
                    : AudioFormat.CHANNEL_IN_MONO;
            int minBuf = AudioRecord.getMinBufferSize(sSampleRate, channelMask,
                    AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf * 2, 8192);
            sAudioRecord = new AudioRecord(MediaRecorder.AudioSource.CAMCORDER, sSampleRate,
                    channelMask, AudioFormat.ENCODING_PCM_16BIT, bufSize);
            if (sAudioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.w(TAG, "CAMCORDER source failed, trying MIC");
                try {
                    sAudioRecord.release();
                } catch (Throwable ignore) {
                }
                sAudioRecord = new AudioRecord(MediaRecorder.AudioSource.MIC, sSampleRate,
                        channelMask, AudioFormat.ENCODING_PCM_16BIT, bufSize);
            }
            if (sAudioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioRecord init failed");
            }
            AudioManager am = sContext == null ? null
                    : (AudioManager) sContext.getSystemService("audio");
            if (am != null) {
                for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                    int type = d.getType();
                    if (type == AudioDeviceInfo.TYPE_USB_DEVICE
                            || type == AudioDeviceInfo.TYPE_USB_HEADSET
                            || type == AudioDeviceInfo.TYPE_USB_ACCESSORY) {
                        boolean ok = sAudioRecord.setPreferredDevice(d);
                        Log.i(TAG, "direct audio device " + d.getProductName() + " -> " + ok);
                        UvcPreviewBridge.diag("direct audio device " + d.getProductName()
                                + " ok=" + ok);
                        break;
                    }
                }
            }
            sAudioRecord.startRecording();
            sDirectAudioOk = true;
            sAudioThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    directAudioLoop();
                }
            }, "UvcAudioDirect");
            sAudioThread.start();
            UvcPreviewBridge.diag("direct audio started " + sSampleRate + "Hz " + sChannels
                    + "ch buf=" + bufSize + " state=" + sAudioRecord.getState());
        } catch (Throwable t) {
            Log.e(TAG, "startDirectAudio failed", t);
            UvcPreviewBridge.diag("direct audio failed: " + t);
            sDirectAudioOk = false;
        }
    }

    private static void directAudioLoop() {
        byte[] buf = new byte[4096];
        while (sRecording) {
            try {
                int n = sAudioRecord.read(buf, 0, buf.length);
                if (n > 0) {
                    queuePcm(buf, 0, n, 9);
                }
            } catch (Throwable t) {
                Log.w(TAG, "directAudioLoop", t);
                break;
            }
        }
        Log.i(TAG, "direct audio loop end");
    }

    private static void stopDirectAudio() {
        try {
            if (sAudioThread != null) {
                sAudioThread.join(800L);
            }
        } catch (Throwable ignore) {
        }
        sAudioThread = null;
        try {
            if (sAudioRecord != null) {
                sAudioRecord.stop();
                sAudioRecord.release();
            }
        } catch (Throwable ignore) {
        }
        sAudioRecord = null;
        sDirectAudioOk = false;
    }

    private static void queuePcm(byte[] data, int offset, int count, int source) {
        if (!sRecording || count <= 0 || data == null) {
            return;
        }
        if (source == 9) {
            if (sPcmSource != 0 && sPcmSource != 9) {
                return;
            }
            if (sPcmSource == 0) {
                if (!hasSignal(data, offset, count)) {
                    return;
                }
                sPcmSource = 9;
                UvcPreviewBridge.diag("direct audio claimed source");
            }
        } else if (!claimSource(source)) {
            return;
        }
        synchronized (LOCK) {
            if (!sRecording || sAudioEncoder == null) {
                return;
            }
            try {
                if (!sAudioPcmSeen) {
                    sAudioPcmSeen = true;
                    long sum = 0;
                    int nz = 0;
                    int n = Math.min(256, count);
                    for (int i = 0; i < n; i++) {
                        sum += data[offset + i];
                        if (data[offset + i] != 0) {
                            nz++;
                        }
                    }
                    UvcPreviewBridge.diag("first PCM src=" + source + " bytes=" + count
                            + " sum=" + sum + " nonzero=" + nz + "/" + n);
                }
                int idx = sAudioEncoder.dequeueInputBuffer(10000);
                if (idx < 0) {
                    return;
                }
                ByteBuffer in = sAudioEncoder.getInputBuffer(idx);
                in.clear();
                int n = Math.min(count, in.remaining());
                in.put(data, offset, n);
                long pts = (System.nanoTime() - sStartNs) / 1000L;
                sAudioEncoder.queueInputBuffer(idx, 0, n, pts, 0);
                drainAudio(false);
            } catch (Throwable t) {
                Log.w(TAG, "queuePcm", t);
            }
        }
    }

    private static void drainAudio(boolean eos) {
        if (sAudioEncoder == null) {
            return;
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int idle = 0;
        while (true) {
            int idx = sAudioEncoder.dequeueOutputBuffer(info, 0);
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!eos) {
                    return;
                }
                if (++idle > 100) {
                    return;
                }
                continue;
            }
            idle = 0;
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                setAudioFormat(sAudioEncoder.getOutputFormat());
                continue;
            }
            if (idx < 0) {
                continue;
            }
            if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                ByteBuffer out = sAudioEncoder.getOutputBuffer(idx);
                if (out != null) {
                    writeSample(false, out, info);
                }
            }
            sAudioEncoder.releaseOutputBuffer(idx, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                return;
            }
        }
    }

    // ------------------------------------------------------------- muxer

    private static void setVideoFormat(MediaFormat f) {
        synchronized (MUX_LOCK) {
            if (!sVideoFormatSet && sMuxer != null) {
                sVideoTrack = sMuxer.addTrack(f);
                sVideoFormatSet = true;
                maybeStartMuxer();
            }
        }
    }

    private static void setAudioFormat(MediaFormat f) {
        synchronized (MUX_LOCK) {
            if (sAudioFormatSet) {
                return;
            }
            if (f != null && sMuxer != null) {
                sAudioTrack = sMuxer.addTrack(f);
                UvcPreviewBridge.diag("audio format " + f);
            }
            sAudioFormatSet = true;
            maybeStartMuxer();
        }
    }

    private static void maybeStartMuxer() {
        if (!sMuxerStarted && sMuxer != null && sVideoFormatSet && sAudioFormatSet) {
            try {
                sMuxer.start();
                sMuxerStarted = true;
                Log.i(TAG, "muxer started video=" + sVideoTrack + " audio=" + sAudioTrack);
                UvcPreviewBridge.diag("muxer started video=" + sVideoTrack + " audio=" + sAudioTrack);
            } catch (Throwable t) {
                Log.e(TAG, "muxer start", t);
            }
        }
    }

    private static void writeSample(boolean video, ByteBuffer buf, MediaCodec.BufferInfo info) {
        synchronized (MUX_LOCK) {
            if (!sMuxerStarted || sMuxer == null) {
                return;
            }
            int track = video ? sVideoTrack : sAudioTrack;
            if (track < 0) {
                return;
            }
            try {
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                sMuxer.writeSampleData(track, buf, info);
                if (!video) {
                    sAudioSamples++;
                    if (sAudioSamples == 1) {
                        UvcPreviewBridge.diag("audio sample#1 pts=" + info.presentationTimeUs
                                + " size=" + info.size);
                    } else if (sAudioSamples % 200 == 0) {
                        UvcPreviewBridge.diag("audio samples=" + sAudioSamples
                                + " pts=" + info.presentationTimeUs);
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "writeSample", t);
                UvcPreviewBridge.diag("writeSample err: " + t);
            }
        }
    }

    private static void cleanup() {
        try {
            if (sEncoder != null) {
                sEncoder.stop();
                sEncoder.release();
            }
        } catch (Throwable ignore) {
        }
        sEncoder = null;
        synchronized (MUX_LOCK) {
            try {
                if (sMuxer != null) {
                    if (sMuxerStarted) {
                        sMuxer.stop();
                    }
                    sMuxer.release();
                }
            } catch (Throwable ignore) {
            }
            sMuxer = null;
            sMuxerStarted = false;
            sVideoFormatSet = false;
            sAudioFormatSet = false;
            sVideoTrack = -1;
            sAudioTrack = -1;
        }
        sFrameBuf = null;
        sLoggedSize = false;
    }

    // -------------------------------------------------------- listener (reflection)

    private static void notifyMinDuration(Object listener) {
        if (listener == null) {
            return;
        }
        try {
            Class<?> lc = Class.forName("com.pedro.rtplibrary.base.recording.RecordController$Listener");
            lc.getMethod("onMinDurationReached").invoke(listener);
            Log.i(TAG, "notify onMinDurationReached");
        } catch (Throwable t) {
            Log.w(TAG, "notifyMinDuration", t);
        }
    }

    private static void notify(Object listener, String status) {
        if (listener == null) {
            return;
        }
        try {
            Class<?> statusClass = Class.forName("com.pedro.rtplibrary.base.recording.RecordController$Status");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object value = Enum.valueOf((Class<Enum>) statusClass, status);
            Class<?> listenerClass = Class.forName("com.pedro.rtplibrary.base.recording.RecordController$Listener");
            Method m = listenerClass.getMethod("onStatusChange", statusClass);
            m.invoke(listener, value);
            Log.i(TAG, "notify " + status);
        } catch (Throwable t) {
            Log.w(TAG, "notify " + status + " failed", t);
        }
    }
}
