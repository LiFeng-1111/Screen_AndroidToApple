package com.local.svcast;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.SSLContext;

import fi.iki.elonen.NanoHTTPD;

/**
 * Serves the receiver page, the CA profile (H.264 mode), the MJPEG stream and the
 * H.264 chunked stream.
 */
public class WebServer extends NanoHTTPD {
    public static final String PAGE_PLAYER = "player";
    public static final String PAGE_SETUP = "setup";

    public interface H264Source {
        void attach(OutputStream out) throws Exception;

        void detach(OutputStream out);
    }

    private final Context ctx;
    private final CertManager certs;
    private final MjpegPipeline mjpeg;
    private final String pageMode;

    private final Map<String, byte[]> assets = new HashMap<>();
    private volatile String publicIp = "";
    private volatile java.util.function.Supplier<String> diag;
    private volatile H264Source h264Source;

    public WebServer(Context ctx, int port, CertManager certs, MjpegPipeline mjpeg,
                     String pageMode) {
        super(port);
        this.ctx = ctx.getApplicationContext();
        this.certs = certs;
        this.mjpeg = mjpeg;
        this.pageMode = pageMode;
    }

    public void setContextInfo(String ip) {
        this.publicIp = ip;
    }

    public void setDiag(java.util.function.Supplier<String> supplier) {
        this.diag = supplier;
    }

    public void setH264Source(H264Source source) {
        this.h264Source = source;
    }

    public void enableTls(String ip) throws Exception {
        SSLContext sc = certs.serverContext(ip);
        makeSecure(sc.getServerSocketFactory(), null);
    }

    @Override
    public Response serve(IHTTPSession session) {
        String uri = session.getUri();
        try {
            if ("/".equals(uri) || "/index.html".equals(uri)) {
                if (PAGE_PLAYER.equals(pageMode)) return asset("index.html", "text/html; charset=utf-8");
                return setupPage();
            }
            if ("/h264".equals(uri)) {
                return h264Stream();
            }
            if ("/ca.mobileconfig".equals(uri)) {
                if (certs == null) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "no cert");
                byte[] body = certs.caMobileConfig().getBytes(StandardCharsets.UTF_8);
                Response r = newFixedLengthResponse(Response.Status.OK,
                        "application/x-apple-aspen-config", new ByteArrayInputStream(body), body.length);
                r.addHeader("Content-Disposition", "attachment; filename=\"svcast-ca.mobileconfig\"");
                r.addHeader("Cache-Control", "no-store");
                return r;
            }
            if ("/ca.crt".equals(uri) || "/ca.pem".equals(uri)) {
                if (certs == null) return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "no cert");
                byte[] pem = certs.caPem().getBytes(StandardCharsets.US_ASCII);
                Response r = newFixedLengthResponse(Response.Status.OK,
                        "application/x-x509-ca-cert", new ByteArrayInputStream(pem), pem.length);
                r.addHeader("Content-Disposition", "attachment; filename=\"svcast-ca.crt\"");
                r.addHeader("Cache-Control", "no-store");
                return r;
            }
            if ("/jpeg".equals(uri)) {
                return jpegStream();
            }
            if ("/ping".equals(uri)) {
                return newFixedLengthResponse(Response.Status.OK, "text/plain", "pong");
            }
            if ("/diag".equals(uri)) {
                String s = diag == null ? "n/a" : diag.get();
                return newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", s);
            }
            if ("/log".equals(uri)) {
                java.io.File f = Log2.file(ctx);
                if (!f.exists()) {
                    return newFixedLengthResponse(Response.Status.OK, "text/plain", "no log");
                }
                byte[] data = java.nio.file.Files.readAllBytes(f.toPath());
                if (data.length > 300_000) {
                    byte[] tail = new byte[300_000];
                    System.arraycopy(data, data.length - tail.length, tail, 0, tail.length);
                    data = tail;
                }
                Response r = newFixedLengthResponse(Response.Status.OK,
                        "text/plain; charset=utf-8", new ByteArrayInputStream(data), data.length);
                r.addHeader("Cache-Control", "no-store");
                return r;
            }
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found");
        } catch (Throwable t) {
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain",
                    String.valueOf(t));
        }
    }

    private Response asset(String name, String mime) throws IOException {
        byte[] data = assets.get(name);
        if (data == null) {
            InputStream in = ctx.getAssets().open(name);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            data = bos.toByteArray();
            assets.put(name, data);
        }
        Response r = newFixedLengthResponse(Response.Status.OK, mime,
                new ByteArrayInputStream(data), data.length);
        r.addHeader("Cache-Control", "no-store, must-revalidate");
        return r;
    }

    private Response h264Stream() throws IOException {
        if (h264Source == null) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "h264 off");
        }
        final PipedInputStream in = new PipedInputStream(1024 * 1024);
        final PipedOutputStream out = new PipedOutputStream(in);
        try {
            h264Source.attach(out);
        } catch (Exception e) {
            try {
                out.close();
            } catch (IOException ignored) {
            }
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, "text/plain",
                    String.valueOf(e));
        }
        InputStream reader = new FilterInputStream(in) {
            @Override
            public void close() throws IOException {
                try {
                    h264Source.detach(out);
                } finally {
                    super.close();
                }
            }
        };
        Response r = newChunkedResponse(Response.Status.OK, "application/octet-stream", reader);
        r.addHeader("Cache-Control", "no-store");
        r.addHeader("X-Accel-Buffering", "no");
        return r;
    }

    private Response jpegStream() throws IOException {
        if (mjpeg == null) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain",
                    "mjpeg mode is off");
        }
        PipedInputStream in = new PipedInputStream(512 * 1024);
        PipedOutputStream out = new PipedOutputStream(in);
        mjpeg.addClient(out);
        Response r = newChunkedResponse(Response.Status.OK, "application/octet-stream", in);
        r.addHeader("Cache-Control", "no-store");
        r.addHeader("X-Accel-Buffering", "no");
        return r;
    }

    private Response setupPage() {
        String ip = publicIp;
        String html = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>安卓串流苹果 · 首次设置</title><style>"
                + "body{font:16px/1.7 -apple-system,'PingFang SC',sans-serif;margin:0 auto;"
                + "padding:24px;background:#fafafa;color:#222;max-width:680px}"
                + "h1{font-size:22px;margin:18px 0 4px}p{margin:8px 0}"
                + ".card{background:#fff;border-radius:14px;padding:16px 18px;"
                + "box-shadow:0 2px 10px rgba(0,0,0,.06);margin:14px 0}"
                + ".btn{display:block;text-align:center;background:#1B5E20;color:#fff;"
                + "text-decoration:none;padding:14px;border-radius:10px;font-size:17px;margin:12px 0}"
                + "code{background:#eceff1;padding:2px 6px;border-radius:5px;word-break:break-all}"
                + ".muted{color:#777;font-size:13px}.ok{color:#1B5E20;font-weight:600}"
                + ".warn{color:#B26A00}</style></head><body>"
                + "<h1>安卓串流苹果 · 首次设置</h1>"
                + "<p class=\"muted\">H.264 模式需要一次性安装证书。打开本页会自动弹出安装提示；"
                + "装完并打开信任后，本页会自动进入播放页。</p>"
                + "<div class=\"card\"><b>① 安装证书</b>"
                + "<a class=\"btn\" href=\"/ca.mobileconfig\">下载并安装证书</a>"
                + "<p class=\"muted\">弹窗点“允许”→ 打开 设置 → 已下载描述文件 → 安装 → 输入密码。</p></div>"
                + "<div class=\"card\"><b>② 打开证书信任（关键）</b>"
                + "<p>设置 → 通用 → 关于本机 → 拉到最底 → <b>证书信任设置</b> →"
                + " 打开 <b>SVCast Local CA</b> 的完全信任。</p></div>"
                + "<div class=\"card\"><b>③ 自动检测</b>"
                + "<p id=\"probe\" class=\"warn\">正在检测证书是否已生效…</p>"
                + "<a class=\"btn\" id=\"go\" href=\"https://" + ip + ":8443/\""
                + " style=\"display:none\">进入播放页</a>"
                + "<p class=\"muted\">检测到信任后会自动跳转；也可以点上面的按钮手动进入。</p></div>"
                + "<div class=\"card\"><b>④ 小提示</b>"
                + "<p class=\"muted\">· 换 Wi-Fi 后 IP 会变，重新打开本页即可，证书不用重装。<br>"
                + "· 不想装证书：安卓 App 里把模式切到“MJPEG（免证书）”，直接打开 "
                + "<code>http://" + ip + ":8080/</code>。</p></div>"
                + "<script>(function(){"
                + "var player='https://" + ip + ":8443/';"
                + "var ping=player+'ping';"
                + "var el=document.getElementById('probe');"
                + "var go=document.getElementById('go');"
                + "var done=false, autoTried=false;"
                + "try{autoTried=sessionStorage.getItem('svcastAuto')==='1';}catch(e){}"
                + "function ok(){if(done)return;done=true;el.className='ok';"
                + "el.textContent='✅ 证书已生效，正在进入播放页…';go.style.display='block';"
                + "setTimeout(function(){location.href=player;},1200);}"
                + "function requestInstall(){if(autoTried)return;autoTried=true;"
                + "try{sessionStorage.setItem('svcastAuto','1');}catch(e){}"
                + "el.textContent='正在请求安装证书… 若没有弹出提示，请点上面的“下载并安装证书”。';"
                + "setTimeout(function(){location.href='/ca.mobileconfig';},900);}"
                + "function bad(){if(done)return;el.className='warn';"
                + "el.textContent='⏳ 还没检测到信任：请先完成 ① ② 两步，装好后回到本页会自动进入。';"
                + "requestInstall();}"
                + "function probe(){if(done)return;try{"
                + "var c=new AbortController();var t=setTimeout(function(){c.abort();},2500);"
                + "fetch(ping,{mode:'no-cors',cache:'no-store',signal:c.signal})"
                + ".then(function(){clearTimeout(t);ok();})"
                + ".catch(function(){clearTimeout(t);bad();});"
                + "}catch(e){}}"
                + "probe();setInterval(probe,3000);"
                + "})();</script>"
                + "</body></html>";
        Response r = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html);
        r.addHeader("Cache-Control", "no-store");
        return r;
    }
}
