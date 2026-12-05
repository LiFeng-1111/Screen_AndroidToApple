package com.local.svcast;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 1001;
    private static final int REQ_NOTIFY = 1002;

    private static final int[][] RES = {
            {1280, 720}, {1600, 900}, {1920, 1080},
            {1280, 960}, {1600, 1200}, {1920, 1440}
    };
    private static final String[] RES_LABEL = {
            "1280×720 (16:9)", "1600×900 (16:9)", "1920×1080 (16:9)",
            "1280×960 (4:3)", "1600×1200 (4:3)", "1920×1440 (4:3)"
    };
    private static final int[] FPS = {24, 30, 45, 60};
    private static final String[] FPS_LABEL = {"24 fps", "30 fps", "45 fps", "60 fps"};
    private static final int[] BITRATE = {4, 8, 12, 20};
    private static final String[] BITRATE_LABEL = {"4 Mbps", "8 Mbps", "12 Mbps", "20 Mbps"};
    private static final String[] MODE_LABEL = {
            "H.264（推荐，需装一次证书）",
            "MJPEG（兼容，免证书，画质一般）"
    };
    private static final String[] MODE_VALUE = {"h264", "mjpeg"};

    private Spinner spRes;
    private Spinner spFps;
    private Spinner spBitrate;
    private Spinner spMode;
    private Button btnStart;
    private TextView tvStatus;
    private TextView tvUrl;
    private TextView tvCertUrl;
    private android.widget.ImageView ivQr;

    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("svcast", MODE_PRIVATE);
        Log2.init(this);
        Log2.i("app start model=" + Build.MODEL + " android=" + Build.VERSION.RELEASE
                + " sdk=" + Build.VERSION.SDK_INT);
        setContentView(buildUi());
        restorePrefs();

        CaptureService.setListener(new CaptureService.StatusListener() {
            @Override
            public void onStatus(final boolean running, final String url, final String detail) {
                runOnUiThread(() -> render(running, url, detail));
            }

            @Override
            public void onError(final String message) {
                runOnUiThread(() -> {
                    tvStatus.setTextColor(Color.parseColor("#B00020"));
                    tvStatus.setText(message);
                });
            }
        });

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        }
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("安卓串流苹果");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTextColor(Color.parseColor("#1B5E20"));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("安卓画面实时投到 iPad：任何 App 在后台运行，iPad 都能看。");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        sub.setPadding(0, dp(6), 0, dp(14));
        root.addView(sub);

        spMode = addSpinner(root, "传输模式", MODE_LABEL);
        spRes = addSpinner(root, "分辨率", RES_LABEL);
        spFps = addSpinner(root, "帧率", FPS_LABEL);
        spBitrate = addSpinner(root, "码率", BITRATE_LABEL);

        btnStart = new Button(this);
        btnStart.setText("开始串流");
        btnStart.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        bp.topMargin = dp(16);
        root.addView(btnStart, bp);
        btnStart.setOnClickListener(v -> toggle());

        tvStatus = new TextView(this);
        tvStatus.setPadding(0, dp(14), 0, 0);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        root.addView(tvStatus);

        tvUrl = new TextView(this);
        tvUrl.setTextIsSelectable(true);
        tvUrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tvUrl.setTextColor(Color.parseColor("#0D47A1"));
        tvUrl.setPadding(0, dp(10), 0, 0);
        root.addView(tvUrl);

        tvCertUrl = new TextView(this);
        tvCertUrl.setTextIsSelectable(true);
        tvCertUrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvCertUrl.setPadding(0, dp(8), 0, 0);
        root.addView(tvCertUrl);

        ivQr = new android.widget.ImageView(this);
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(dp(200), dp(200));
        qp.gravity = Gravity.CENTER_HORIZONTAL;
        qp.topMargin = dp(10);
        ivQr.setLayoutParams(qp);
        ivQr.setVisibility(View.GONE);
        root.addView(ivQr);

        Button logBtn = new Button(this);
        logBtn.setText("查看 / 分享日志");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        root.addView(logBtn, lp);
        logBtn.setOnClickListener(v -> showLog());

        Button aliveBtn = new Button(this);
        aliveBtn.setText("后台保活设置");
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(6);
        root.addView(aliveBtn, lp2);
        aliveBtn.setOnClickListener(v -> {
            try {
                startActivity(new Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
        });

        Button hwBtn = new Button(this);
        hwBtn.setText("华为：应用启动管理");
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp3.topMargin = dp(6);
        root.addView(hwBtn, lp3);
        hwBtn.setOnClickListener(v -> {
            String[][] targets = {
                    {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                    {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"},
                    {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"}
            };
            for (String[] t : targets) {
                try {
                    Intent i = new Intent();
                    i.setComponent(new android.content.ComponentName(t[0], t[1]));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    return;
                } catch (Exception ignored) {
                }
            }
            try {
                startActivity(new Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
        });

        TextView steps = new TextView(this);
        steps.setText("\n使用步骤\n"
                + "1. 手机和 iPad 连同一个 Wi-Fi（或 iPad 连手机热点）。\n"
                + "2. 点“开始串流”，系统弹窗里务必选“整个屏幕”，不要选“分享单个应用”，"
                + "否则切到游戏就没画面了。\n"
                + "3. H.264 模式（推荐）：iPad 扫码打开首次设置页，页面会自动弹出安装证书提示；"
                + "允许后到 设置 → 已下载描述文件 → 安装，再到 证书信任设置 打开完全信任。\n"
                + "4. MJPEG 模式：不需要证书，直接用 iPad 打开播放地址。\n"
                + "5. 画面方向跟随手机，iPad 横放即可；单击切换适应/填充，双击显示状态。\n\n"
                + "提示：安卓端请把屏幕常亮打开、关掉电池优化，并在系统里允许本应用后台运行，"
                + "否则切到游戏后系统可能停掉录屏。\n"
                + "日志文件：" + Log2.file(this).getAbsolutePath());
        steps.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        steps.setTextColor(Color.parseColor("#444444"));
        steps.setPadding(0, dp(18), 0, dp(30));
        root.addView(steps);

        return scroll;
    }

    private Spinner addSpinner(LinearLayout parent, String label, String[] items) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setPadding(0, dp(12), 0, dp(2));
        parent.addView(tv);

        Spinner sp = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(adapter);
        parent.addView(sp, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent2, View view, int position, long id) {
                savePrefs();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent2) {
            }
        });
        return sp;
    }

    private void restorePrefs() {
        spMode.setSelection(prefs.getInt("mode", 0));
        spRes.setSelection(prefs.getInt("res", 4));
        spFps.setSelection(prefs.getInt("fps", 1));
        spBitrate.setSelection(prefs.getInt("bitrate", 1));
    }

    private void savePrefs() {
        prefs.edit()
                .putInt("mode", spMode.getSelectedItemPosition())
                .putInt("res", spRes.getSelectedItemPosition())
                .putInt("fps", spFps.getSelectedItemPosition())
                .putInt("bitrate", spBitrate.getSelectedItemPosition())
                .apply();
    }

    private void render(boolean running, String url, String detail) {
        btnStart.setText(running ? "停止串流" : "开始串流");
        tvStatus.setTextColor(Color.parseColor("#333333"));
        tvStatus.setText(running ? ("运行中 · " + detail) : "未运行");
        if (running && !TextUtils.isEmpty(url)) {
            tvUrl.setText(url);
            String target = url.startsWith("https://")
                    ? url.replace("https://", "http://").replace(":8443", ":8080")
                    : url;
            if (url.startsWith("https://")) {
                tvCertUrl.setText("首次设置页（先装证书）：" + target);
            } else {
                tvCertUrl.setText("免证书模式：iPad 直接打开上面的地址，扫码也行");
            }
            android.graphics.Bitmap bmp = qr(target, dp(200));
            if (bmp != null) {
                ivQr.setImageBitmap(bmp);
                ivQr.setVisibility(View.VISIBLE);
            }
        } else {
            tvUrl.setText("");
            tvCertUrl.setText("");
            ivQr.setVisibility(View.GONE);
        }
    }

    private void showLog() {
        java.io.File f = Log2.file(this);
        String text;
        try {
            byte[] all = java.nio.file.Files.readAllBytes(f.toPath());
            int start = Math.max(0, all.length - 120_000);
            text = new String(all, start, all.length - start, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            text = "日志为空或读不到：\n" + f.getAbsolutePath() + "\n" + e;
        }
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        final String payload = text;
        new android.app.AlertDialog.Builder(this)
                .setTitle("日志（" + f.getAbsolutePath() + "）")
                .setView(sv)
                .setPositiveButton("分享", (d, w) -> {
                    Intent send = new Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "SVCast 日志")
                            .putExtra(Intent.EXTRA_TEXT, payload);
                    startActivity(Intent.createChooser(send, "分享日志"));
                })
                .setNegativeButton("关闭", null)
                .show();
        sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
    }

    private void toggle() {
        if (CaptureService.isRunning()) {
            Intent i = new Intent(this, CaptureService.class).setAction("stop");
            startService(i);
            return;
        }
        if (ensureBatteryExemption()) startCapture();
    }

    private boolean ensureBatteryExemption() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm.isIgnoringBatteryOptimizations(getPackageName())) return true;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("允许后台运行")
                    .setMessage("切到游戏后系统可能会停掉录屏。建议把「安卓串流苹果」加入电池优化白名单。")
                    .setPositiveButton("去设置", (d, w) -> {
                        try {
                            startActivity(new Intent(
                                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    android.net.Uri.parse("package:" + getPackageName())));
                        } catch (Exception ignored) {
                        }
                    })
                    .setNegativeButton("先继续", (d, w) -> startCapture())
                    .show();
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    private void startCapture() {
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        Intent capture;
        if (Build.VERSION.SDK_INT >= 34) {
            // Force whole-display capture: the "share a single app" option would capture
            // only this app and stop working as soon as the user switches to the game.
            capture = mpm.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay());
        } else {
            capture = mpm.createScreenCaptureIntent();
        }
        startActivityForResult(capture, REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "未授权屏幕录制", Toast.LENGTH_SHORT).show();
            return;
        }
        int[] res = RES[Math.max(0, spRes.getSelectedItemPosition())];
        int fps = FPS[Math.max(0, spFps.getSelectedItemPosition())];
        int mbps = BITRATE[Math.max(0, spBitrate.getSelectedItemPosition())];
        String mode = MODE_VALUE[Math.max(0, spMode.getSelectedItemPosition())];

        Intent svc = new Intent(this, CaptureService.class)
                .setAction("start")
                .putExtra("code", resultCode)
                .putExtra("data", data)
                .putExtra("w", res[0])
                .putExtra("h", res[1])
                .putExtra("fps", fps)
                .putExtra("bitrate", mbps * 1_000_000)
                .putExtra("mode", mode);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
        else startService(svc);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private android.graphics.Bitmap qr(String text, int size) {
        try {
            com.google.zxing.common.BitMatrix m = new com.google.zxing.MultiFormatWriter()
                    .encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size);
            int w = m.getWidth();
            int h = m.getHeight();
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    px[y * w + x] = m.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
                }
            }
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    w, h, android.graphics.Bitmap.Config.ARGB_8888);
            bmp.setPixels(px, 0, w, 0, 0, w, h);
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    protected void onDestroy() {
        Log2.i("activity onDestroy");
        CaptureService.setListener(null);
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        Log2.i("activity onPause");
        super.onPause();
    }

    @Override
    protected void onResume() {
        Log2.i("activity onResume");
        super.onResume();
    }
}
