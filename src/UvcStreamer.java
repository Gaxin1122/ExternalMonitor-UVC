package com.sonymobile.extmonitorapp.uvc;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/**
 * RTMP publishing on top of the UVC stream.
 *
 * Sony/pedro would normally feed their own VideoEncoder into RtmpClient, but the
 * adapter short-circuits prepareVideo(), so pedro never owns an encoder. Here we
 * encode H.264/AAC ourselves and push the frames into pedro's RtmpClient, which
 * keeps Sony's connect callbacks and UI state working.
 */
public final class UvcStreamer {
    private static final String TAG = "UvcStreamer";
    private static final Object LOCK = new Object();

    private static final int SAMPLE_RATE = 48000;
    private static final int CHANNELS = 2;
    private static final int AUDIO_BITRATE = 128000;

    private static Object sClient;
    private static MediaCodec sVideo;
    private static MediaCodec sAudio;
    private static volatile boolean sStreaming;
    private static volatile boolean sVideoInfoSent;
    private static int sW;
    private static int sH;
    private static long sStartNs;
    private static byte[] sFrameBuf;
    private static byte[] sPcmBuf;

    private static Method mSendVideo;
    private static Method mSendAudio;
    private static Method mSetVideoInfo;
    private static Method mDisconnect;

    private UvcStreamer() {
    }

    public static boolean isStreaming() {
        return sStreaming;
    }

    /** Called from UvcCamera2.startStream(url). */
    public static void start(String url, Object checker, int width, int height) {
        synchronized (LOCK) {
            if (sStreaming) {
                return;
            }
            try {
                int w = width > 0 ? width : 1920;
                int h = height > 0 ? height : 1080;
                sW = w & ~1;
                sH = h & ~1;
                sStartNs = System.nanoTime();

                Class<?> checkerCls = Class.forName("com.pedro.rtmp.utils.ConnectCheckerRtmp");
                Class<?> clientCls = Class.forName("com.pedro.rtmp.rtmp.RtmpClient");
                Constructor<?> ctor = clientCls.getConstructor(checkerCls);
                Object watched = checker;
                try {
                    watched = Proxy.newProxyInstance(checker.getClass().getClassLoader(),
                            new Class<?>[] { checkerCls }, new InvocationHandler() {
                                @Override
                                public Object invoke(Object proxy, Method method, Object[] args)
                                        throws Throwable {
                                    String extra = "";
                                    if (args != null && args.length > 0 && args[0] != null) {
                                        extra = " " + args[0];
                                    }
                                    UvcPreviewBridge.diag("rtmp cb " + method.getName() + extra);
                                    try {
                                        return method.invoke(checker, args);
                                    } catch (Throwable t) {
                                        return null;
                                    }
                                }
                            });
                } catch (Throwable ignore) {
                    UvcPreviewBridge.diag("rtmp checker wrap failed");
                }
                sClient = ctor.newInstance(watched);

                clientCls.getMethod("setVideoResolution", int.class, int.class)
                        .invoke(sClient, sW, sH);
                clientCls.getMethod("setFps", int.class).invoke(sClient, 30);
                clientCls.getMethod("setAudioInfo", int.class, boolean.class)
                        .invoke(sClient, SAMPLE_RATE, true);
                clientCls.getMethod("setOnlyVideo", boolean.class).invoke(sClient, false);

                mSendVideo = clientCls.getMethod("sendVideo", ByteBuffer.class,
                        MediaCodec.BufferInfo.class);
                mSendAudio = clientCls.getMethod("sendAudio", ByteBuffer.class,
                        MediaCodec.BufferInfo.class);
                mSetVideoInfo = clientCls.getMethod("setVideoInfo", ByteBuffer.class,
                        ByteBuffer.class, ByteBuffer.class);
                mDisconnect = clientCls.getMethod("disconnect");

                sVideoInfoSent = false;
                sStreaming = true;
                clientCls.getMethod("connect", String.class).invoke(sClient, url);
                UvcPreviewBridge.diag("rtmp connect " + url);

                startVideoEncoder(sW, sH);
                startAudioEncoder();
                startStatsWatchdog(sClient);
            } catch (Throwable t) {
                Log.e(TAG, "start failed", t);
                UvcPreviewBridge.diag("rtmp start failed: " + t);
                sStreaming = false;
                cleanup();
            }
        }
    }

    public static void stop() {
        synchronized (LOCK) {
            if (!sStreaming && sClient == null) {
                return;
            }
            sStreaming = false;
            try {
                signalEos(sVideo);
                signalEos(sAudio);
                drain(true);
            } catch (Throwable ignore) {
            }
            try {
                if (mDisconnect != null && sClient != null) {
                    mDisconnect.invoke(sClient);
                }
            } catch (Throwable t) {
                Log.w(TAG, "disconnect", t);
            }
            cleanup();
            UvcPreviewBridge.diag("rtmp stopped");
        }
    }

    // ------------------------------------------------------------ encoders

    private static void startVideoEncoder(int w, int h) throws Exception {
        MediaFormat fmt = MediaFormat.createVideoFormat("video/avc", w, h);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, Math.max(8_000_000, w * h * 4));
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        sVideo = MediaCodec.createEncoderByType("video/avc");
        sVideo.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        sVideo.start();
        UvcPreviewBridge.diag("rtmp video encoder started " + w + "x" + h);
    }

    private static void startAudioEncoder() throws Exception {
        MediaFormat fmt = MediaFormat.createAudioFormat("audio/mp4a-latm", SAMPLE_RATE, CHANNELS);
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
        sAudio = MediaCodec.createEncoderByType("audio/mp4a-latm");
        sAudio.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        sAudio.start();
        UvcPreviewBridge.diag("rtmp audio encoder started");
    }

    private static void signalEos(MediaCodec codec) {
        try {
            if (codec == null) {
                return;
            }
            int idx = codec.dequeueInputBuffer(10000);
            if (idx >= 0) {
                codec.queueInputBuffer(idx, 0, 0, (System.nanoTime() - sStartNs) / 1000L,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            }
        } catch (Throwable ignore) {
        }
    }

    // ------------------------------------------------------------ video path

    public static void onFrame(ByteBuffer frame) {
        if (!sStreaming) {
            return;
        }
        synchronized (LOCK) {
            if (sVideo == null) {
                return;
            }
            try {
                int ySize = sW * sH;
                int need = ySize + ySize / 2;
                frame.rewind();
                if (frame.remaining() < need) {
                    return;
                }
                if (sFrameBuf == null || sFrameBuf.length < need) {
                    sFrameBuf = new byte[need];
                }
                frame.get(sFrameBuf, 0, need);

                int idx = sVideo.dequeueInputBuffer(10000);
                if (idx < 0) {
                    return;
                }
                ByteBuffer in = sVideo.getInputBuffer(idx);
                in.clear();
                in.put(sFrameBuf, 0, need);
                sVideo.queueInputBuffer(idx, 0, need, (System.nanoTime() - sStartNs) / 1000L, 0);
                drain(false);
            } catch (Throwable t) {
                Log.w(TAG, "onFrame", t);
            }
        }
    }

    // ------------------------------------------------------------ audio path

    public static void onPcm(ByteBuffer buf, int count) {
        if (!sStreaming || sAudio == null || count <= 0) {
            return;
        }
        synchronized (LOCK) {
            if (!sStreaming || sAudio == null) {
                return;
            }
            try {
                int start = UvcRecorder.pcmStartPublic(buf, count);
                int end = UvcRecorder.pcmEndPublic(buf, count);
                if (end - start <= 0) {
                    return;
                }
                if (sPcmBuf == null || sPcmBuf.length < (end - start)) {
                    sPcmBuf = new byte[end - start];
                }
                ByteBuffer dup = buf.duplicate();
                dup.position(start);
                dup.limit(end);
                dup.get(sPcmBuf, 0, end - start);

                int idx = sAudio.dequeueInputBuffer(10000);
                if (idx < 0) {
                    return;
                }
                ByteBuffer in = sAudio.getInputBuffer(idx);
                in.clear();
                int n = Math.min(end - start, in.remaining());
                in.put(sPcmBuf, 0, n);
                sAudio.queueInputBuffer(idx, 0, n, (System.nanoTime() - sStartNs) / 1000L, 0);
                drain(false);
            } catch (Throwable t) {
                Log.w(TAG, "onPcm", t);
            }
        }
    }

    // ------------------------------------------------------------ mux to rtmp

    private static void drain(boolean eos) {
        drainOne(sVideo, true, eos);
        drainOne(sAudio, false, eos);
    }

    private static void drainOne(MediaCodec codec, boolean video, boolean eos) {
        if (codec == null) {
            return;
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int idle = 0;
        while (true) {
            int idx;
            try {
                idx = codec.dequeueOutputBuffer(info, 0);
            } catch (Throwable t) {
                return;
            }
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!eos) {
                    return;
                }
                if (++idle > 60) {
                    return;
                }
                continue;
            }
            idle = 0;
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f = codec.getOutputFormat();
                if (video) {
                    sendVideoInfo(f);
                }
                continue;
            }
            if (idx < 0) {
                continue;
            }
            ByteBuffer out = codec.getOutputBuffer(idx);
            if (out != null && info.size > 0) {
                boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (!config) {
                    try {
                        if (video && mSendVideo != null) {
                            mSendVideo.invoke(sClient, out, info);
                        } else if (!video && mSendAudio != null) {
                            mSendAudio.invoke(sClient, out, info);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "send", t);
                    }
                }
            }
            codec.releaseOutputBuffer(idx, false);
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                return;
            }
        }
    }

    /** Extract SPS/PPS from the encoder format and hand them to RtmpClient. */
    private static void sendVideoInfo(MediaFormat fmt) {
        if (sVideoInfoSent || mSetVideoInfo == null || sClient == null) {
            return;
        }
        try {
            ByteBuffer sps = null;
            ByteBuffer pps = null;
            ByteBuffer csd0 = fmt.getByteBuffer("csd-0");
            ByteBuffer csd1 = fmt.getByteBuffer("csd-1");
            if (csd0 != null) {
                sps = stripStartCode(csd0);
            }
            if (csd1 != null) {
                pps = stripStartCode(csd1);
            }
            if (sps != null && pps != null) {
                UvcPreviewBridge.diag("rtmp sps hex=" + hexOf(sps) + " pps hex=" + hexOf(pps));
                mSetVideoInfo.invoke(sClient, sps, pps, null);
                sVideoInfoSent = true;
                UvcPreviewBridge.diag("rtmp video info sent sps=" + sps.remaining()
                        + " pps=" + pps.remaining());
            }
        } catch (Throwable t) {
            Log.w(TAG, "sendVideoInfo", t);
            UvcPreviewBridge.diag("rtmp video info failed: " + t);
        }
    }

    private static ByteBuffer stripStartCode(ByteBuffer src) {
        ByteBuffer dup = src.duplicate();
        byte[] data = new byte[dup.remaining()];
        dup.get(data);
        int i = 0;
        while (i + 3 < data.length
                && !(data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 0 && data[i + 3] == 1)) {
            if (data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1) {
                i += 3;
                break;
            }
            i++;
        }
        if (i + 3 < data.length && data[i] == 0 && data[i + 1] == 0
                && data[i + 2] == 0 && data[i + 3] == 1) {
            i += 4;
        }
        return ByteBuffer.wrap(data, i, data.length - i);
    }


    /** Periodically dump the RTMP client state so a black receiver is diagnosable. */
    private static void startStatsWatchdog(final Object client) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 30; i++) {
                    try {
                        Thread.sleep(2000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!sStreaming) {
                        return;
                    }
                    try {
                        Class<?> c = client.getClass();
                        boolean streaming = (Boolean) c.getMethod("getIsStreaming").invoke(client);
                        long sentV = ((Number) c.getMethod("getSentVideoFrames")
                                .invoke(client)).longValue();
                        long totalV = ((Number) c.getMethod("getTotalVideoFrames")
                                .invoke(client)).longValue();
                        long sentA = ((Number) c.getMethod("getSentAudioFrames")
                                .invoke(client)).longValue();
                        UvcPreviewBridge.diag("rtmp stats streaming=" + streaming
                                + " totalVideo=" + totalV + " sentVideo=" + sentV
                                + " sentAudio=" + sentA);
                    } catch (Throwable ignore) {
                    }
                }
            }
        }, "UvcRtmpStats");
        t.setDaemon(true);
        t.start();
    }


    private static String hexOf(ByteBuffer buf) {
        try {
            ByteBuffer d = buf.duplicate();
            int n = Math.min(d.remaining(), 48);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) {
                sb.append(String.format("%02x", d.get(d.position() + i)));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void cleanup() {
        try {
            if (sVideo != null) {
                sVideo.stop();
                sVideo.release();
            }
        } catch (Throwable ignore) {
        }
        sVideo = null;
        try {
            if (sAudio != null) {
                sAudio.stop();
                sAudio.release();
            }
        } catch (Throwable ignore) {
        }
        sAudio = null;
        sClient = null;
        sFrameBuf = null;
        sPcmBuf = null;
        sVideoInfoSent = false;
    }
}
