package com.local.svcast;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.List;

public class H264Encoder {
    public interface Listener {
        void onAvcC(byte[] avcC);

        void onFrame(byte[] avcc, long ptsUs, boolean key);

        default void onCsd(byte[] csd0, byte[] csd1) {
        }

        default void onRawSample(byte[] annexB, long ptsUs, int flags) {
        }

        void onError(String message);
    }

    private MediaCodec codec;
    private Surface surface;
    private Thread loop;
    private volatile boolean running;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private byte[] avcC;
    private int width;
    private int height;

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public Surface prepare(int w, int h, int fps, int bitrate) throws Exception {
        width = w;
        height = h;
        MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        fmt.setInteger(MediaFormat.KEY_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
        fmt.setInteger(MediaFormat.KEY_LEVEL,
                MediaCodecInfo.CodecProfileLevel.AVCLevel41);
        fmt.setInteger(MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
        if (Build.VERSION.SDK_INT >= 30) {
            fmt.setInteger(MediaFormat.KEY_LATENCY, 0);
        }
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        surface = codec.createInputSurface();
        return surface;
    }

    public void start(final Listener listener) {
        codec.start();
        running = true;
        loop = new Thread(() -> {
            try {
                while (running) {
                    int idx = codec.dequeueOutputBuffer(info, 10000);
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat of = codec.getOutputFormat();
                        byte[] csd0 = toBytes(of.getByteBuffer("csd-0"));
                        byte[] csd1 = toBytes(of.getByteBuffer("csd-1"));
                        byte[] cfg = AvcUtils.buildAvcC(csd0, csd1);
                        if (cfg != null) {
                            avcC = cfg;
                            listener.onAvcC(cfg);
                        }
                        if (csd0 != null) {
                            listener.onCsd(csd0, csd1);
                        }
                    } else if (idx >= 0) {
                        ByteBuffer buf = codec.getOutputBuffer(idx);
                        if (buf != null && info.size > 0) {
                            byte[] raw = new byte[info.size];
                            buf.position(info.offset);
                            buf.limit(info.offset + info.size);
                            buf.get(raw);
                            boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                            listener.onRawSample(raw, info.presentationTimeUs, info.flags);
                            List<byte[]> nals = AvcUtils.splitAnnexB(raw);
                            if (!nals.isEmpty()) {
                                listener.onFrame(AvcUtils.toAvcc(nals), info.presentationTimeUs, key);
                            }
                        }
                        codec.releaseOutputBuffer(idx, false);
                    }
                }
            } catch (Throwable t) {
                listener.onError(String.valueOf(t));
            }
        }, "h264-encoder");
        loop.start();
    }

    public byte[] getAvcC() {
        return avcC;
    }

    public void requestKeyFrame() {
        try {
            if (codec == null) return;
            android.os.Bundle b = new android.os.Bundle();
            b.putInt(android.media.MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            codec.setParameters(b);
        } catch (Exception ignored) {
        }
    }

    public void stop() {
        running = false;
        if (loop != null) {
            try {
                loop.join(800);
            } catch (InterruptedException ignored) {
            }
            loop = null;
        }
        if (codec != null) {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            try {
                codec.release();
            } catch (Exception ignored) {
            }
            codec = null;
        }
        if (surface != null) {
            try {
                surface.release();
            } catch (Exception ignored) {
            }
            surface = null;
        }
    }

    private static byte[] toBytes(ByteBuffer b) {
        if (b == null) return null;
        ByteBuffer d = b.duplicate();
        byte[] out = new byte[d.remaining()];
        d.get(out);
        return out;
    }
}
