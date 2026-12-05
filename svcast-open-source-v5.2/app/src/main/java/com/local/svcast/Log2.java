package com.local.svcast;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Tiny append-only logger: logcat + a file the user can pull off the phone. */
public final class Log2 {
    private static final String TAG = "SVCast";
    private static File file;

    private Log2() {
    }

    public static synchronized void init(Context ctx) {
        if (file != null) return;
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) dir = ctx.getFilesDir();
        file = new File(dir, "svcast.log");
    }

    public static File file(Context ctx) {
        init(ctx);
        return file;
    }

    public static void i(String msg) {
        Log.i(TAG, msg);
        synchronized (Log2.class) {
            if (file == null) return;
            try (FileWriter w = new FileWriter(file, true)) {
                w.write(new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date()));
                w.write(" ");
                w.write(msg);
                w.write("\n");
            } catch (Exception ignored) {
            }
        }
    }

    public static void e(String msg, Throwable t) {
        i(msg + " :: " + t);
    }
}
