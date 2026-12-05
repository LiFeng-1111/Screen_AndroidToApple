package com.local.svcast;

import java.io.OutputStream;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * H.264 over plain HTTPS chunked: the exact transport that proved stable for MJPEG,
 * without WebSocket/TLS-session quirks. Packet layout matches the WebSocket version:
 * [type 1][flags 1][pts 8][len 4][payload].
 */
public class H264Hub {
    private static final int TYPE_CONFIG = 1;
    private static final int TYPE_VIDEO = 2;

    private final Set<OutputStream> clients = ConcurrentHashMap.newKeySet();
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(3);
    private volatile byte[] config;
    private volatile boolean running;
    private Thread sender;
    private volatile long dropped;
    private volatile Runnable keyFrameRequester;

    public void setKeyFrameRequester(Runnable r) {
        keyFrameRequester = r;
    }

    public int clientCount() {
        return clients.size();
    }

    public long dropped() {
        return dropped;
    }

    public void startSender() {
        running = true;
        sender = new Thread(() -> {
            while (running) {
                try {
                    byte[] pkt = queue.poll(200, TimeUnit.MILLISECONDS);
                    if (pkt == null) continue;
                    for (OutputStream os : clients) {
                        try {
                            os.write(pkt);
                            os.flush();
                        } catch (Exception e) {
                            clients.remove(os);
                            dropped++;
                        }
                    }
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "h264-sender");
        sender.start();
    }

    public void addClient(OutputStream out) {
        clients.add(out);
        byte[] cfg = config;
        if (cfg != null) {
            try {
                out.write(cfg);
                out.flush();
            } catch (Exception e) {
                clients.remove(out);
            }
        }
        Runnable r = keyFrameRequester;
        if (r != null) {
            try {
                r.run();
            } catch (Exception ignored) {
            }
        }
        Log2.i("h264 client attached, total=" + clients.size());
    }

    public void removeClient(OutputStream out) {
        clients.remove(out);
        Log2.i("h264 client detached, total=" + clients.size());
    }

    public void publishConfig(byte[] avcC) {
        config = packet(TYPE_CONFIG, false, 0, avcC);
        enqueue(config, true);
    }

    public void publishFrame(byte[] avcc, long ptsUs, boolean key) {
        enqueue(packet(TYPE_VIDEO, key, ptsUs, avcc), key);
    }

    private void enqueue(byte[] pkt, boolean key) {
        if (clients.isEmpty() && !key) return;
        if (key) {
            queue.clear();
            queue.offer(pkt);
        } else if (!queue.offer(pkt)) {
            dropped++;
        }
    }

    private static byte[] packet(int type, boolean key, long ptsUs, byte[] payload) {
        byte[] out = new byte[14 + payload.length];
        out[0] = (byte) type;
        out[1] = (byte) (key ? 1 : 0);
        for (int i = 0; i < 8; i++) {
            out[2 + i] = (byte) (ptsUs >>> (56 - 8 * i));
        }
        int len = payload.length;
        out[10] = (byte) (len >>> 24);
        out[11] = (byte) (len >>> 16);
        out[12] = (byte) (len >>> 8);
        out[13] = (byte) len;
        System.arraycopy(payload, 0, out, 14, len);
        return out;
    }

    public void shutdown() {
        running = false;
        if (sender != null) {
            sender.interrupt();
            sender = null;
        }
        clients.clear();
        config = null;
    }
}
