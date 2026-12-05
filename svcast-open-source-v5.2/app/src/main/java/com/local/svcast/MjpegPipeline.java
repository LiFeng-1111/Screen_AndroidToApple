package com.local.svcast;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.HandlerThread;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * MJPEG capture at a fixed size (the stream keeps the phone's rotation as-is;
 * the iPad is rotated by hand when needed).
 */
public class MjpegPipeline {
    private final int width;
    private final int height;
    private final int quality;
    private final List<OutputStream> clients = new CopyOnWriteArrayList<>();

    private MediaProjection projection;
    private ImageReader reader;
    private VirtualDisplay display;
    private HandlerThread thread;
    private Handler handler;
    private volatile long frames;

    public MjpegPipeline(int width, int height, int quality) {
        this.width = width;
        this.height = height;
        this.quality = quality;
    }

    public long frames() {
        return frames;
    }

    public int clients() {
        return clients.size();
    }

    public void addClient(OutputStream out) {
        clients.add(out);
    }

    public void start(MediaProjection projection, int dpi) {
        this.projection = projection;
        thread = new HandlerThread("mjpeg");
        thread.start();
        handler = new Handler(thread.getLooper());
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(this::onImage, handler);
        display = projection.createVirtualDisplay("mjpeg", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, handler);
        Log2.i("mjpeg capture " + width + "x" + height);
    }

    private void onImage(ImageReader r) {
        Image image = null;
        try {
            image = r.acquireLatestImage();
            if (image == null) return;
            if (clients.isEmpty()) return;

            int w = image.getWidth();
            int h = image.getHeight();
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int rowStride = plane.getRowStride();
            int pixelStride = plane.getPixelStride();
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            if (rowStride == w * pixelStride) {
                bmp.copyPixelsFromBuffer(buf);
            } else {
                byte[] out = new byte[w * 4 * h];
                byte[] row = new byte[rowStride];
                for (int y = 0; y < h; y++) {
                    buf.position(y * rowStride);
                    int n = Math.min(rowStride, buf.remaining());
                    buf.get(row, 0, n);
                    System.arraycopy(row, 0, out, y * w * 4, w * 4);
                }
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(out));
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(160 * 1024);
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos);
            bmp.recycle();
            byte[] jpeg = bos.toByteArray();
            frames++;

            byte[] header = new byte[]{
                    (byte) (jpeg.length >>> 24), (byte) (jpeg.length >>> 16),
                    (byte) (jpeg.length >>> 8), (byte) jpeg.length};
            for (OutputStream os : clients) {
                try {
                    os.write(header);
                    os.write(jpeg);
                    os.flush();
                } catch (Exception e) {
                    clients.remove(os);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (image != null) image.close();
        }
    }

    public void stop() {
        clients.clear();
        if (display != null) {
            display.release();
            display = null;
        }
        if (reader != null) {
            reader.close();
            reader = null;
        }
        if (thread != null) {
            thread.quitSafely();
            thread = null;
        }
        projection = null;
    }
}
