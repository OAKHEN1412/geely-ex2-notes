package com.oakhen.perfbench;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

/** Fan-out of log lines: logcat tag PerfBench, app files dir, /sdcard/Download/perfbench.txt (best effort), and an in-memory listener (UI). */
final class Report {
    static final String TAG = "PerfBench";
    interface Sink { void line(String s); }

    private final List<Writer> writers = new ArrayList<>();
    final List<String> paths = new ArrayList<>();
    private final Sink ui;

    Report(Context ctx, Sink ui) {
        this.ui = ui;
        open(new File(ctx.getExternalFilesDir(null), "perfbench.txt"));
        open(new File(ctx.getFilesDir(), "perfbench.txt"));
        File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        if (dl != null) { dl.mkdirs(); open(new File(dl, "perfbench.txt")); }
    }

    private void open(File f) {
        try {
            File p = f.getParentFile();
            if (p != null) p.mkdirs();
            writers.add(new OutputStreamWriter(new FileOutputStream(f, false), "UTF-8"));
            paths.add(f.getAbsolutePath());
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "cannot write report to " + f + ": " + e);
        }
    }

    synchronized void log(String s) {
        for (String line : s.split("\n")) {
            Log.i(TAG, line);
            for (Writer w : writers) {
                try { w.write(line + "\n"); w.flush(); } catch (IOException ignored) { }
            }
            if (ui != null) ui.line(line);
        }
    }

    void close() {
        for (Writer w : writers) { try { w.close(); } catch (IOException ignored) { } }
    }
}
