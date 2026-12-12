package com.aliothmoon.maafw.bridge;

import android.os.Environment;

import com.aliothmoon.maafw.BuildConfig;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 触摸注入取证日志。
 *
 * <p>logcat 缓冲会被长时间任务冲掉，这里单独落到应用外部 files/log 下，
 * 方便出包复现后直接 adb pull。只记录 DOWN/UP，不记录 MOVE，避免滑动时刷屏。</p>
 */
final class TouchTrace {

    private static final Object LOCK = new Object();
    private static final long MAX_BYTES = 2L * 1024 * 1024;
    private static final String FILE_NAME = "touch-trace.log";
    private static final SimpleDateFormat TIME =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    private static File logFile;

    private TouchTrace() {
    }

    static void down(int x, int y, int contact, int displayId,
                     InputControlUtils.TouchResult result) {
        write("down", x, y, contact, displayId, "result=" + result);
    }

    static void up(int x, int y, int contact, int displayId, boolean swipe,
                   long heldMs, float fps, long minHoldMs, long padMs,
                   InputControlUtils.TouchResult result) {
        write("up", x, y, contact, displayId,
                (swipe ? "swipe" : "tap")
                        + " held=" + heldMs + "ms"
                        + " fps=" + String.format(Locale.US, "%.1f", fps)
                        + " minHold=" + minHoldMs + "ms"
                        + " pad=" + padMs + "ms"
                        + " result=" + result);
    }

    private static void write(String phase, int x, int y, int contact, int displayId,
                              String detail) {
        String line = TIME.format(new Date())
                + " " + phase
                + " display=" + displayId
                + " contact=" + contact
                + " at=(" + x + "," + y + ")"
                + " " + detail
                + "\n";
        synchronized (LOCK) {
            try {
                File file = file();
                if (file.length() > MAX_BYTES) {
                    File old = new File(file.getParentFile(), FILE_NAME + ".1");
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                    //noinspection ResultOfMethodCallIgnored
                    file.renameTo(old);
                }
                try (FileWriter writer = new FileWriter(file, true)) {
                    writer.write(line);
                }
            } catch (IOException ignored) {
                // 取证日志不能影响正常点击
            }
        }
    }

    private static File file() throws IOException {
        if (logFile != null) {
            return logFile;
        }
        File dir = new File(Environment.getExternalStorageDirectory(),
                "Android/data/" + BuildConfig.APPLICATION_ID + "/files/log");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("cannot create " + dir);
        }
        logFile = new File(dir, FILE_NAME);
        return logFile;
    }
}
