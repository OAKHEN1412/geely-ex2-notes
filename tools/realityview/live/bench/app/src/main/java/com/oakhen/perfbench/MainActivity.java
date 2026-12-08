package com.oakhen.perfbench;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * adb shell am start -n com.oakhen.perfbench/.MainActivity --es models all --ei runs 30
 * extras: models = "all" | comma list of substrings of file names (default all)
 *         runs (default 30), warmup (default 5)
 *         modes = comma list of cpu1,cpu2,cpu4,cpu8,gpu,gpugl,gpucl,nnapi (default cpu1,cpu2,cpu4,gpu,gpugl,nnapi)
 *         dir   = model directory (default: /data/local/tmp/perf, then <externalFiles>/perf, /sdcard/Download/perf, /sdcard/perf)
 *         info  = "only" -> print device/GLES info and stop

 *         maxsec = per (model,mode) time budget for warmup+runs (default 90 s); slow configs report fewer runs
 *         java  = false -> skip the plain-Java geometry timing (--ez java false)
 */
public class MainActivity extends Activity {
    private TextView tv;
    private ScrollView sv;
    private volatile boolean running;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        tv = new TextView(this);
        tv.setTextSize(11);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setPadding(16, 16, 16, 16);
        sv = new ScrollView(this);
        sv.addView(tv);
        setContentView(sv);
        start(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        start(intent);
    }

    private void start(Intent in) {
        if (running) { return; }
        running = true;
        tv.setText("");
        final String models = in.hasExtra("models") ? in.getStringExtra("models") : "all";
        final int runs = in.getIntExtra("runs", 30);
        final int warmup = in.getIntExtra("warmup", 5);
        final String modes = in.hasExtra("modes") ? in.getStringExtra("modes") : "cpu1,cpu2,cpu4,gpu,gpugl,nnapi";
        final String dir = in.getStringExtra("dir");
        final boolean infoOnly = "only".equals(in.getStringExtra("info"));
        final boolean javaToo = in.getBooleanExtra("java", true);
        Bench.maxSec = in.getIntExtra("maxsec", 90);
        new Thread(() -> {
            Report rep = new Report(this, s -> runOnUiThread(() -> { tv.append(s + "\n"); sv.fullScroll(ScrollView.FOCUS_DOWN); }));
            try {
                rep.log("PerfBench 1.0  runs=" + runs + " warmup=" + warmup + " models=" + models + " modes=" + modes);
                rep.log("report files: " + rep.paths);
                rep.log("==== DEVICE ====");
                rep.log(GlInfo.describe(this));
                if (!infoOnly && javaToo) JavaBench.run(this, rep, Math.max(5, Math.min(runs, 20)));
                if (!infoOnly) {
                    File d = findDir(dir, rep);
                    if (d == null) rep.log("ERROR no model directory found (push *.tflite to /data/local/tmp/perf/)");
                    else {
                        List<File> files = new ArrayList<>();
                        File[] all = d.listFiles((x, n) -> n.endsWith(".tflite"));
                        if (all != null) { Arrays.sort(all); files.addAll(Arrays.asList(all)); }
                        List<File> sel = new ArrayList<>();
                        for (File f : files) {
                            if (models.equals("all")) { sel.add(f); continue; }
                            for (String m : models.split(",")) if (!m.isEmpty() && f.getName().contains(m)) { sel.add(f); break; }
                        }
                        rep.log("==== MODELS in " + d + ": " + sel.size() + " ====");
                        for (File f : sel) rep.log("  " + f.getName() + "  " + (f.length() / 1024) + " KB");
                        Bench bench = new Bench(this, rep);
                        for (File f : sel) for (String m : modes.split(",")) bench.run(f, m.trim(), runs, warmup);
                    }
                }
                rep.log("==== DONE ====  report: " + rep.paths);
            } catch (Throwable t) {
                rep.log("FATAL " + t);
            } finally {
                rep.close();
                running = false;
            }
        }, "bench").start();
    }

    private File findDir(String explicit, Report rep) {
        List<String> c = new ArrayList<>();
        if (explicit != null) c.add(explicit);
        c.add("/data/local/tmp/perf");
        File ef = getExternalFilesDir(null);
        if (ef != null) c.add(new File(ef, "perf").getAbsolutePath());
        c.add("/sdcard/Download/perf");
        c.add("/sdcard/perf");
        for (String p : c) {
            File f = new File(p);
            File[] l = f.listFiles((x, n) -> n.endsWith(".tflite"));
            rep.log("model dir candidate " + p + " -> " + (l == null ? "not readable / missing" : l.length + " .tflite"));
            if (l != null && l.length > 0) return f;
        }
        return null;
    }
}
