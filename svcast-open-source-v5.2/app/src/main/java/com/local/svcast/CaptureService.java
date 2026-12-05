package com.local.svcast;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;

import java.io.File;
import java.io.OutputStream;

import fi.iki.elonen.NanoHTTPD;

public class CaptureService extends Service {
    public interface StatusListener {
        void onStatus(boolean running, String url, String detail);

        void onError(String message);
    }

    public static final String MODE_MJPEG = "mjpeg";
    public static final String MODE_H264 = "h264";

    private static volatile StatusListener listener;
    private static volatile boolean running;
    private static volatile String lastUrl = "";
    private static volatile String lastDetail = "";

    public static void setListener(StatusListener l) {
        listener = l;
        if (l != null) l.onStatus(running, lastUrl, lastDetail);
    }

    public static boolean isRunning() {
        return running;
    }

    private MediaProjection projection;
    private VirtualDisplay display;
    private H264Encoder encoder;
    private H264Hub h264Hub;
    private WebServer http;
    private WebServer https;
    private MjpegPipeline mjpeg;
    private CertManager certs;
    private HandlerThread worker;
    private Handler handler;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private String mode = MODE_H264;
    private long frames;
    private long lastFrames;
    private long lastTick;
    private volatile long lastAttach;
    private long lastHb;
    private AudioTrack silentTrack;
    private Thread silentThread;
    private volatile boolean silentRunning;

    @Override
    public void onCreate() {
        super.onCreate();
        Log2.init(this);
        Log2.i("service onCreate");
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            Log2.e("uncaught in " + t.getName(), e);
            if (prev != null) prev.uncaughtException(t, e);
        });
        worker = new HandlerThread("capture");
        worker.start();
        handler = new Handler(worker.getLooper());
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        Log2.i("onTaskRemoved");
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && "stop".equals(intent.getAction())) {
            handler.post(this::shutdown);
            return START_NOT_STICKY;
        }
        if (intent == null) return START_NOT_STICKY;
        Log2.i("onStartCommand action=" + intent.getAction() + " mode=" + intent.getStringExtra("mode"));
        startForegroundInternal();
        final Intent data = intent;
        handler.post(() -> boot(data));
        return START_NOT_STICKY;
    }

    private void startForegroundInternal() {
        String ch = "svcast";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(ch, "串流服务", NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, ch)
                .setContentTitle("安卓串流苹果 · 运行中")
                .setContentText("用 iPad Safari 打开应用里显示的地址")
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, n);
        }
    }

    private void boot(Intent intent) {
        try {
            int code = intent.getIntExtra("code", 0);
            Intent data = intent.getParcelableExtra("data");
            int w = intent.getIntExtra("w", 1600);
            int h = intent.getIntExtra("h", 1200);
            int fps = intent.getIntExtra("fps", 30);
            int bitrate = intent.getIntExtra("bitrate", 8_000_000);
            mode = intent.getStringExtra("mode");
            if (mode == null) mode = MODE_H264;

            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(code, data);
            if (projection == null) throw new IllegalStateException("屏幕录制授权失败");

            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    Log2.i("projection onStop (system or user stopped capture)");
                    handler.post(CaptureService.this::shutdown);
                }

                @Override
                public void onCapturedContentVisibilityChanged(boolean isVisible) {
                    Log2.i("projection content visible=" + isVisible);
                }

                @Override
                public void onCapturedContentResize(int width, int height) {
                    Log2.i("projection content resize " + width + "x" + height);
                }
            }, new Handler(Looper.getMainLooper()));

            DisplayMetrics dm = new DisplayMetrics();
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            wm.getDefaultDisplay().getRealMetrics(dm);
            int dpi = dm.densityDpi;

            final String ip = Net.localIpv4();
            String url = "http://" + ip + ":8080/";

            if (MODE_H264.equals(mode)) {
                certs = new CertManager(new File(getFilesDir(), "pki"));

                final H264Hub hub = new H264Hub();
                h264Hub = hub;
                hub.setKeyFrameRequester(() -> {
                    if (encoder != null) encoder.requestKeyFrame();
                });
                hub.startSender();

                http = new WebServer(this, 8080, certs, null, WebServer.PAGE_SETUP);
                http.setContextInfo(ip);
                http.setDiag(() -> "mode=h264 frames=" + frames
                        + " clients=" + hub.clientCount()
                        + " dropped=" + hub.dropped());
                http.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);

                https = new WebServer(this, 8443, certs, null, WebServer.PAGE_PLAYER);
                https.setContextInfo(ip);
                https.enableTls(ip);
                https.setH264Source(new WebServer.H264Source() {
                    @Override
                    public void attach(java.io.OutputStream out) {
                        hub.addClient(out);
                    }

                    @Override
                    public void detach(java.io.OutputStream out) {
                        hub.removeClient(out);
                    }
                });
                https.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);

                encoder = new H264Encoder();
                Surface surface = encoder.prepare(w, h, fps, bitrate);
                display = projection.createVirtualDisplay("svcast", w, h, dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        surface, null, null);
                encoder.start(new H264Encoder.Listener() {
                    @Override
                    public void onAvcC(byte[] avcC) {
                        hub.publishConfig(avcC);
                    }

                    @Override
                    public void onFrame(byte[] avcc, long ptsUs, boolean key) {
                        frames++;
                        hub.publishFrame(avcc, ptsUs, key);
                    }

                    @Override
                    public void onError(String message) {
                        Log2.i("encoder error: " + message);
                        postError("编码失败: " + message);
                    }
                });
                url = "https://" + ip + ":8443/";

            } else if (MODE_MJPEG.equals(mode)) {
                mjpeg = new MjpegPipeline(w, h, 72);
                http = new WebServer(this, 8080, null, mjpeg, WebServer.PAGE_PLAYER);
                http.setContextInfo(ip);
                http.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
                mjpeg.start(projection, dpi);
                url = "http://" + ip + ":8080/";
            }

            acquireLocks();
            startSilentAudio();
            running = true;
            lastUrl = url;
            lastDetail = detailForMode();
            Log2.i("boot ok mode=" + mode + " url=" + url + " " + w + "x" + h + "@" + fps);
            postStatus();
            startStats();
        } catch (Throwable t) {
            Log2.e("boot failed", t);
            postError("启动失败: " + t);
            handler.postDelayed(this::shutdown, 300);
        }
    }

    private String detailForMode() {
        return "已就绪";
    }

    private void startStats() {
        frames = 0;
        lastTick = System.currentTimeMillis();
        lastFrames = 0;
        lastAttach = System.currentTimeMillis();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                try {
                    long now = System.currentTimeMillis();
                    long gap = now - lastTick;
                    if (gap > 15_000) {
                        Log2.i("FREEZE GAP " + gap + "ms (process was suspended by the system)");
                    }
                    double sec = Math.max(0.001, (now - lastTick) / 1000.0);
                    if (MODE_H264.equals(mode)) {
                        long df = frames - lastFrames;
                        lastFrames = frames;
                        lastDetail = String.format("%.0f fps · %d 个接收端",
                                df / sec, h264Hub != null ? h264Hub.clientCount() : 0);
                        if (now - lastHb > 5000) {
                            lastHb = now;
                            Log2.i("hb frames=" + frames + " clients="
                                    + (h264Hub != null ? h264Hub.clientCount() : 0));
                        }
                    } else if (MODE_MJPEG.equals(mode)) {
                        long f = mjpeg != null ? mjpeg.frames() : 0;
                        long df = f - lastFrames;
                        lastFrames = f;
                        lastDetail = String.format("%.0f fps · %d 个接收端",
                                df / sec, mjpeg != null ? mjpeg.clients() : 0);
                    } else {
                        lastDetail = detailForMode();
                    }
                    lastTick = now;
                    postStatus();
                } catch (Throwable ignored) {
                }
                handler.postDelayed(this, 1000);
            }
        }, 1000);
    }

    /**
     * Playing silence keeps the process in the "active audio" category, which most
     * OEM power managers refuse to freeze — the usual fix for "works while visible,
     * freezes a few seconds after switching apps".
     */
    private void startSilentAudio() {
        try {
            int sr = 44100;
            int min = AudioTrack.getMinBufferSize(sr,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            int size = Math.max(min, 8192);
            silentTrack = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build())
                    .setBufferSizeInBytes(size)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            silentTrack.play();
            silentRunning = true;
            silentThread = new Thread(() -> {
                byte[] zeros = new byte[4096];
                while (silentRunning) {
                    try {
                        int n = silentTrack.write(zeros, 0, zeros.length);
                        if (n <= 0) Thread.sleep(20);
                    } catch (Throwable e) {
                        return;
                    }
                }
            }, "silent-audio");
            silentThread.start();
            Log2.i("silent audio keepalive started");
        } catch (Throwable t) {
            Log2.e("silent audio failed", t);
        }
    }

    private void stopSilentAudio() {
        silentRunning = false;
        if (silentThread != null) {
            silentThread.interrupt();
            silentThread = null;
        }
        if (silentTrack != null) {
            try {
                silentTrack.stop();
            } catch (Exception ignored) {
            }
            try {
                silentTrack.release();
            } catch (Exception ignored) {
            }
            silentTrack = null;
        }
    }

    private void acquireLocks() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        // Keep the display on for the whole session: when the phone screen sleeps,
        // EMUI/HarmonyOS drops the Wi-Fi hotspot and every socket aborts with
        // "Software caused connection abort" a few seconds later.
        wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE,
                "svcast:screen");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
        Log2.i("screen wake lock acquired");
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        int lockMode = Build.VERSION.SDK_INT >= 29
                ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
        wifiLock = wm.createWifiLock(lockMode, "svcast:wifi");
        wifiLock.setReferenceCounted(false);
        wifiLock.acquire();
    }

    private void releaseLocks() {        try {
            if (wakeLock != null) wakeLock.release();
        } catch (Exception ignored) {
        }
        try {
            if (wifiLock != null) wifiLock.release();
        } catch (Exception ignored) {
        }
        wakeLock = null;
        wifiLock = null;
    }

    private void shutdown() {
        if (!running && projection == null) {
            stopSelf();
            return;
        }
        Log2.i("shutdown");
        running = false;
        stopSilentAudio();
        if (display != null) {
            display.release();
            display = null;
        }
        if (encoder != null) {
            encoder.stop();
            encoder = null;
        }
        if (mjpeg != null) {
            mjpeg.stop();
            mjpeg = null;
        }
        if (h264Hub != null) {
            h264Hub.shutdown();
            h264Hub = null;
        }
        if (https != null) {
            https.stop();
            https = null;
        }
        if (http != null) {
            http.stop();
            http = null;
        }
        if (projection != null) {
            projection.stop();
            projection = null;
        }
        releaseLocks();
        lastUrl = "";
        lastDetail = "";
        postStatus();
        stopForeground(true);
        stopSelf();
    }

    private void postStatus() {
        StatusListener l = listener;
        if (l != null) l.onStatus(running, lastUrl, lastDetail);
    }

    private void postError(String msg) {
        StatusListener l = listener;
        if (l != null) l.onError(msg);
    }

    @Override
    public void onDestroy() {
        running = false;
        stopSilentAudio();
        releaseLocks();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
