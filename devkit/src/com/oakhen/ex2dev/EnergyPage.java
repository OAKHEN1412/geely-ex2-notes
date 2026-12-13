package com.oakhen.ex2dev;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * หน้า "พลังงาน" ในหน้า OAKHEN (แบบหน้า Energy ของ Tesla): ระยะที่คาดจากการขับจริงเทียบกับที่รถบอก, Wh/km,
 * แอร์กินไฟกี่ %, กราฟแบต % ตามระยะของการขับตอนนี้/ล่าสุด และ Wh/km รายการขับ (วาดด้วย Canvas)
 * โหลดข้อมูลนอกเธรด UI ทุก 20 วิ เฉพาะตอนหน้านี้แสดงอยู่ · อ่านอย่างเดียว ไม่สั่งรถ
 */
final class EnergyPage extends LinearLayout {
    private static final long REFRESH_MS = 20000;
    private final int BG, SURFACE, SURFACE2, SEP, TEXT, TEXT2, TEXT3, ACCENT, ACCENT_TEXT, LINE, PRESSED;
    private static final int GREEN = 0xFF30D158, ORANGE = 0xFFFF9F0A;
    private final boolean narrow;
    private final float density;

    private TextView predV, predSub, predNote, predConf, consV, consSub, consSub2, acV, acSub, acSub2, socTitle, status, capValue;
    private Chart socChart, barChart;
    private boolean running, loading;

    private final Runnable tick = new Runnable() {
        public void run() {
            load();
            if (running) postDelayed(this, REFRESH_MS);
        }
    };

    EnergyPage(Context c, boolean dark) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        narrow = c.getResources().getDisplayMetrics().widthPixels / density < 1100;
        if (dark) {
            BG = OakUi.BG; SURFACE = OakUi.SURFACE; SURFACE2 = OakUi.FILL; SEP = 0xFF232428;
            TEXT = OakUi.TXT; TEXT2 = OakUi.TXT2; TEXT3 = 0xFF8E8E96; ACCENT = OakUi.ACC; ACCENT_TEXT = OakUi.ACC_TXT;
            LINE = 0xFF34D399; PRESSED = 0x26FFFFFF;
        } else {
            BG = 0xFFF1F5F9; SURFACE = 0xFFFFFFFF; SURFACE2 = 0xFFE9EDF1; SEP = 0xFFE2E8F0;
            TEXT = 0xFF0F172A; TEXT2 = 0xFF475569; TEXT3 = 0xFF64748B; ACCENT = OakUi.ACC; ACCENT_TEXT = 0xFF2F55C7;
            LINE = 0xFF059669; PRESSED = 0x14000000;
        }
        setOrientation(VERTICAL);
        build();
    }

    // ---------- โครงหน้า ----------

    private void build() {
        LinearLayout tiles = new LinearLayout(getContext());
        tiles.setOrientation(narrow ? VERTICAL : HORIZONTAL);
        addView(tiles, lp(-1, -2, 0, dp(24)));

        LinearLayout t1 = tile(tiles, "คาดว่าวิ่งได้ (จากการขับจริง)", 1.25f);
        predV = big(t1, ACCENT_TEXT);
        predSub = line(t1, 18, TEXT2, 2);
        predConf = line(t1, 15, TEXT, 8);
        predConf.setPadding(dp(10), dp(3), dp(10), dp(3));
        predNote = line(t1, 15, TEXT3, 6);

        LinearLayout t2 = tile(tiles, "อัตราสิ้นเปลือง", 1f);
        consV = big(t2, TEXT);
        consSub = line(t2, 17, TEXT2, 2);
        consSub2 = line(t2, 15, TEXT3, 6);

        LinearLayout t3 = tile(tiles, "แอร์กินไฟ", 1f);
        acV = big(t3, TEXT);
        acSub = line(t3, 17, TEXT2, 2);
        acSub2 = line(t3, 15, TEXT3, 6);

        LinearLayout charts = new LinearLayout(getContext());
        charts.setOrientation(narrow ? VERTICAL : HORIZONTAL);
        addView(charts, lp(-1, -2, 0, dp(16)));
        LinearLayout c1 = card(charts, 1f);
        socTitle = line(c1, 17, TEXT2, 0);
        socTitle.setText("แบต % ตามระยะทาง");
        socChart = new Chart(getContext(), false);
        c1.addView(socChart, lp(-1, dp(260), 0, dp(10)));
        LinearLayout c2 = card(charts, 1f);
        line(c2, 17, TEXT2, 0).setText("Wh/km การขับล่าสุด (เส้นประ = ค่าที่ใช้คาดการณ์)");
        barChart = new Chart(getContext(), true);
        c2.addView(barChart, lp(-1, dp(260), 0, dp(10)));

        // ตั้งค่าความจุ
        LinearLayout g = new LinearLayout(getContext());
        g.setBackground(round(SURFACE, 18));
        g.setGravity(Gravity.CENTER_VERTICAL);
        g.setMinimumHeight(dp(76));
        g.setPadding(dp(20), dp(12), dp(20), dp(12));
        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(VERTICAL);
        texts.addView(text("ความจุแบตที่ใช้งานได้", 20, TEXT, false));
        texts.addView(text("ใช้คำนวณ kWh จาก % แบต · EX2 = 39.4 kWh", 15, TEXT2, false), lp(-1, -2, 0, dp(3)));
        g.addView(texts, lp(0, -2, 1f, 0));
        capValue = text("–", 18, TEXT2, false);
        g.addView(capValue, lp(-2, -2, 0, 0));
        View chev = new View(getContext());
        chev.setBackground(new IconDrawable("chevron-right", TEXT3));
        LinearLayout.LayoutParams cl = lp(dp(26), dp(26), 0, 0);
        cl.leftMargin = dp(14);
        g.addView(chev, cl);
        g.setClickable(true);
        g.setForeground(new RippleDrawable(ColorStateList.valueOf(PRESSED), null, round(0xFFFFFFFF, 18)));
        g.setOnClickListener(v -> editCapacity());
        addView(g, lp(-1, -2, 0, dp(24)));

        TextView foot = text("Wh/km วัดจาก % แบตที่ลด × ความจุ ÷ ระยะ (เฉพาะตอนขับ ไม่นับช่วงจอด/ชาร์จ) · แบตจากรถเป็นจำนวนเต็ม "
                + "จึงวัดจากจังหวะที่เลขแบตเปลี่ยน และไม่ใช้ช่วงสั้นเกินไป · แอร์กินไฟ = เวลาเปิดแอร์ × ~1 kW (ปรับตามอุณหภูมิที่ตั้ง) — เป็นค่าประมาณ",
                15, TEXT3, false);
        foot.setPadding(dp(20), 0, dp(20), 0);
        addView(foot, lp(-1, -2, 0, dp(8)));
        status = text("กำลังคำนวณ…", 14, TEXT3, false);
        status.setPadding(dp(20), 0, dp(20), 0);
        addView(status, lp(-1, -2, 0, dp(6)));
    }

    private LinearLayout tile(LinearLayout parent, String label, float weight) {
        LinearLayout t = card(parent, weight);
        t.addView(text(label, 16, TEXT2, false));
        return t;
    }

    private LinearLayout card(LinearLayout parent, float weight) {
        LinearLayout t = new LinearLayout(getContext());
        t.setOrientation(VERTICAL);
        t.setBackground(round(SURFACE, 18));
        t.setPadding(dp(22), dp(20), dp(22), dp(20));
        boolean vertical = parent.getOrientation() == VERTICAL;
        LinearLayout.LayoutParams l = vertical ? lp(-1, -2, 0, parent.getChildCount() > 0 ? dp(14) : 0) : lp(0, -1, weight, 0);
        if (!vertical && parent.getChildCount() > 0) l.leftMargin = dp(14);
        parent.addView(t, l);
        return t;
    }

    private TextView big(LinearLayout parent, int color) {
        TextView v = text("–", narrow ? 40 : 52, color, true);
        parent.addView(v, lp(-2, -2, 0, dp(4)));
        return v;
    }

    private TextView line(LinearLayout parent, float sp, int color, int topDp) {
        TextView v = text("", sp, color, false);
        parent.addView(v, lp(-2, -2, 0, dp(topDp)));
        return v;
    }

    // ---------- ข้อมูล ----------

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); setRunning(getWindowVisibility() == VISIBLE); }
    @Override protected void onDetachedFromWindow() { setRunning(false); super.onDetachedFromWindow(); }
    @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(v); setRunning(v == VISIBLE && isAttachedToWindow()); }

    private void setRunning(boolean on) {
        if (on == running) return;
        running = on;
        removeCallbacks(tick);
        if (on) post(tick);
    }

    private void load() {
        if (loading) return;
        loading = true;
        final Context app = getContext().getApplicationContext();
        new Thread(() -> {
            EnergyMath.Summary s = null;
            try { s = EnergyApi.summary(app); } catch (Throwable t) { android.util.Log.w(EnergyLog.TAG, "page", t); }
            final EnergyMath.Summary r = s;
            final long bytes = EnergyLog.sizeBytes(app);
            post(() -> { loading = false; if (r != null) render(r, bytes); else status.setText("คำนวณไม่ได้"); });
        }, "ex2-energy").start();
    }

    private void render(EnergyMath.Summary r, long bytes) {
        capValue.setText(String.format(Locale.US, "%.1f kWh", r.capacity));
        predV.setText(EnergyMath.ok(r.predRange) ? Math.round(r.predRange) + " km" : "–");
        String car = EnergyMath.ok(r.carRange) ? "รถบอก " + Math.round(r.carRange) + " km" : "รถบอก –";
        if (EnergyMath.ok(r.carRange) && EnergyMath.ok(r.predRange)) {
            long d = Math.round(r.predRange - r.carRange);
            car += d == 0 ? " (ตรงกัน)" : String.format(Locale.US, " (%s%d km)", d > 0 ? "+" : "", d);
        }
        if (EnergyMath.ok(r.soc)) car += String.format(Locale.US, " · แบต %.0f%% ≈ %.1f kWh", r.soc, r.soc / 100 * r.capacity);
        predSub.setText(car);
        String conf = r.confidence.equals("high") ? "มั่นใจสูง" : r.confidence.equals("mid") ? "มั่นใจปานกลาง" : "ข้อมูลยังน้อย";
        int cc = r.confidence.equals("high") ? GREEN : r.confidence.equals("mid") ? LINE : ORANGE;
        predConf.setText(conf);
        predConf.setTextColor(cc);
        GradientDrawable chip = round(SURFACE2, 10);
        predConf.setBackground(chip);
        predNote.setText(r.note);

        consV.setText(Math.round(r.consWhKm) + " Wh/km");
        String w50 = r.w50 != null && r.w50.valid ? String.valueOf(Math.round(r.w50.whkm())) : "–";
        String w200 = r.w200 != null && r.w200.valid ? String.valueOf(Math.round(r.w200.whkm())) : "–";
        consSub.setText("50 km ล่าสุด " + w50 + " · 200 km ล่าสุด " + w200);
        consSub2.setText(String.format(Locale.US, "≈ %.1f kWh/100 km · เต็มแบตวิ่งได้ ~%.0f km", r.consWhKm / 10, r.capacity * 1000 / r.consWhKm));

        if (EnergyMath.ok(r.acEnergyShare)) acV.setText("~" + Math.round(r.acEnergyShare * 100) + "%");
        else acV.setText("–");
        acSub.setText(EnergyMath.ok(r.acTimeShare) ? "เปิดแอร์ " + Math.round(r.acTimeShare * 100) + "% ของเวลาขับ" : "ยังไม่มีข้อมูลแอร์");
        acSub2.setText(EnergyMath.ok(r.acGainKm) && r.acGainKm >= 1 ? "ถ้าปิดแอร์ วิ่งได้เพิ่ม ~" + Math.round(r.acGainKm) + " km"
                : EnergyMath.ok(r.acEnergyShare) ? "แทบไม่มีผลกับระยะ" : "ต้องขับอีกสักหน่อยถึงจะประมาณได้");

        // กราฟแบต % ตามระยะ
        String when = "";
        if (r.drive != null) {
            when = r.driveActive ? "การขับตอนนี้" : "การขับล่าสุด " + new SimpleDateFormat("d/M HH:mm", Locale.US).format(new Date(r.drive.start));
            when += String.format(Locale.US, " · %.1f km", r.drive.km);
            if (EnergyMath.ok(r.drive.whkm)) when += " · " + Math.round(r.drive.whkm) + " Wh/km";
        }
        socTitle.setText("แบต % ตามระยะทาง" + (when.isEmpty() ? "" : " — " + when));
        socChart.setLine(r.driveKm, r.driveSoc, r.consWhKm / (r.capacity * 10));

        // แท่ง Wh/km (เก่า → ใหม่)
        int n = 0;
        for (int i = r.segments.size() - 1; i >= 0 && n < 10; i--) if (r.segments.get(i).km >= 1) n++;
        double[] v = new double[n];
        String[] lab = new String[n];
        int k = n - 1;
        for (int i = r.segments.size() - 1; i >= 0 && k >= 0; i--) {
            EnergyMath.Segment g = r.segments.get(i);
            if (g.km < 1) continue;
            v[k] = g.whkm;
            lab[k] = String.format(Locale.US, "%.0f km", g.km);
            k--;
        }
        barChart.setBars(v, lab, r.consWhKm);

        status.setText(String.format(Locale.US, "อัปเดต %s · %d จุดข้อมูล (30 วัน) · %d KB",
                new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()), r.samples, bytes / 1024));
    }

    /** ตั้งความจุด้วยปุ่ม −/+ (แป้นพิมพ์บนจอรถใช้ไม่ได้) · ขั้น/ขอบเขตอยู่ที่ EnergyMath.stepCapacity · กดค้าง = เลื่อนต่อเนื่อง */
    private void editCapacity() {
        final float[] cur = {EnergyMath.stepCapacity(EnergyApi.usable(getContext()), 0)};
        final TextView val = text(fmtKwh(cur[0]), 34, TEXT, true);
        val.setGravity(Gravity.CENTER);
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(16), dp(20), dp(16), dp(8));
        row.addView(stepBtn("−", -1, cur, val), lp(dp(72), dp(72), 0, 0));
        row.addView(val, lp(dp(160), -2, 0, 0));
        row.addView(stepBtn("+", 1, cur, val), lp(dp(72), dp(72), 0, 0));
        new AlertDialog.Builder(getContext())
                .setTitle("ความจุแบตที่ใช้งานได้ (kWh)")
                .setView(row)
                .setPositiveButton("บันทึก", (d, w) -> {
                    EnergyApi.setUsable(getContext(), cur[0]);
                    load();
                })
                .setNeutralButton("ค่าเริ่มต้น", (d, w) -> {
                    Prefs.of(getContext()).edit().remove(EnergyApi.K_USABLE).apply();
                    EnergyApi.setUsable(getContext(), 0);   // ล้าง cache
                    load();
                })
                .setNegativeButton("ยกเลิก", null)
                .show();
    }

    private static String fmtKwh(float v) { return String.format(Locale.US, "%.1f", v); }

    private TextView stepBtn(String label, final int dir, final float[] cur, final TextView val) {
        final TextView b = text(label, 32, TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(SURFACE2, 36));
        b.setClickable(true);
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable rep = new Runnable() {
            int n;
            public void run() {
                cur[0] = EnergyMath.stepCapacity(cur[0], dir);
                val.setText(fmtKwh(cur[0]));
                n++;
                h.postDelayed(this, n < 8 ? 160 : 70);
            }
        };
        b.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    rep.run();   // นับ 1 ครั้งทันที แล้วค่อยวนซ้ำถ้ากดค้าง
                    b.setAlpha(0.6f);
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    h.removeCallbacks(rep);
                    b.setAlpha(1f);
                    return true;
                default:
                    return true;
            }
        });
        return b;
    }

    // ---------- กราฟ ----------

    /** กราฟเส้น (แบต % ตามระยะ + เส้นประตามอัตราที่คาด) หรือแท่ง (Wh/km รายการขับ + เส้นประค่าเฉลี่ย) */
    private final class Chart extends View {
        private final boolean bars;
        private double[] xs = new double[0], ys = new double[0];
        private String[] labels = new String[0];
        private double slope = Double.NaN, ref = Double.NaN;
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG),
                stroke = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), dash = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        Chart(Context c, boolean bars) {
            super(c);
            this.bars = bars;
            float sd = c.getResources().getDisplayMetrics().scaledDensity;
            grid.setColor(SEP); grid.setStrokeWidth(Math.max(1, density));
            label.setColor(TEXT2); label.setTextSize(14 * sd);
            stroke.setColor(LINE); stroke.setStyle(Paint.Style.STROKE); stroke.setStrokeWidth(3.5f * density);
            stroke.setStrokeJoin(Paint.Join.ROUND); stroke.setStrokeCap(Paint.Cap.ROUND);
            fill.setColor(ACCENT);
            dash.setColor(TEXT3); dash.setStyle(Paint.Style.STROKE); dash.setStrokeWidth(2 * density);
            dash.setPathEffect(new DashPathEffect(new float[]{8 * density, 6 * density}, 0));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void setLine(double[] km, double[] soc, double pctPerKm) {
            xs = km; ys = soc; slope = pctPerKm;
            setContentDescription(km.length == 0 ? "ยังไม่มีข้อมูลการขับ" : String.format(Locale.US, "แบตจาก %.0f%% เหลือ %.0f%% ใน %.1f km", soc[0], soc[soc.length - 1], km[km.length - 1]));
            invalidate();
        }

        void setBars(double[] whkm, String[] lab, double avg) {
            ys = whkm; labels = lab; ref = avg;
            setContentDescription("Wh/km " + whkm.length + " การขับล่าสุด");
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float left = 52 * density, right = w - 12 * density, top = 14 * density, bottom = h - 30 * density;
            if (ys.length == 0) {
                label.setTextAlign(Paint.Align.CENTER);
                c.drawText(bars ? "ยังไม่มีการขับที่ยาวพอ" : "ยังไม่มีข้อมูลการขับ — ขับรถแล้วกราฟจะขึ้นเอง", w / 2, h / 2, label);
                return;
            }
            if (bars) drawBars(c, left, right, top, bottom); else drawLine(c, left, right, top, bottom);
        }

        private void drawLine(Canvas c, float left, float right, float top, float bottom) {
            double maxX = Math.max(1, xs[xs.length - 1]);
            double lo = 100, hi = 0;
            for (double y : ys) { lo = Math.min(lo, y); hi = Math.max(hi, y); }
            if (EnergyMath.ok(slope)) lo = Math.min(lo, ys[0] - slope * maxX);
            lo = Math.max(0, Math.floor((lo - 2) / 5) * 5);
            hi = Math.min(100, Math.ceil((hi + 2) / 5) * 5);
            if (hi - lo < 10) { hi = Math.min(100, lo + 10); lo = hi - 10; }
            yGrid(c, left, right, top, bottom, lo, hi, "%");
            label.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i <= 4; i++) {
                double x = maxX * i / 4;
                c.drawText(x >= 10 || i == 0 ? String.format(Locale.US, "%.0f km", x) : String.format(Locale.US, "%.1f", x),
                        left + (float) (x / maxX) * (right - left), bottom + 22 * density, label);
            }
            if (EnergyMath.ok(slope) && slope > 0) {   // ถ้าใช้ไฟตามอัตราที่คาด แบตจะลดแบบนี้
                path.reset();
                path.moveTo(left, py(ys[0], lo, hi, top, bottom));
                path.lineTo(right, py(ys[0] - slope * maxX, lo, hi, top, bottom));
                c.drawPath(path, dash);
            }
            path.reset();
            for (int i = 0; i < xs.length; i++) {
                float x = left + (float) (xs[i] / maxX) * (right - left), y = py(ys[i], lo, hi, top, bottom);
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            c.drawPath(path, stroke);
            fill.setColor(LINE);
            c.drawCircle(left + (float) (xs[xs.length - 1] / maxX) * (right - left), py(ys[ys.length - 1], lo, hi, top, bottom), 6 * density, fill);
        }

        private void drawBars(Canvas c, float left, float right, float top, float bottom) {
            double hi = EnergyMath.ok(ref) ? ref * 1.3 : 200;
            for (double y : ys) if (EnergyMath.ok(y)) hi = Math.max(hi, y * 1.15);
            hi = Math.ceil(hi / 50) * 50;
            yGrid(c, left, right, top, bottom, 0, hi, "");
            int n = ys.length;
            float slot = (right - left) / Math.max(n, 6), bw = slot * 0.62f;
            label.setTextAlign(Paint.Align.CENTER);
            fill.setColor(ACCENT);
            for (int i = 0; i < n; i++) {
                float cx = left + slot * (i + 0.5f);
                if (EnergyMath.ok(ys[i])) {
                    float y = py(ys[i], 0, hi, top, bottom);
                    c.drawRoundRect(cx - bw / 2, y, cx + bw / 2, bottom, 6 * density, 6 * density, fill);
                    label.setColor(TEXT);
                    c.drawText(String.valueOf(Math.round(ys[i])), cx, y - 6 * density, label);
                } else {
                    label.setColor(TEXT3);
                    c.drawText("สั้น", cx, bottom - 8 * density, label);
                }
                label.setColor(TEXT2);
                c.drawText(labels[i], cx, bottom + 22 * density, label);
            }
            if (EnergyMath.ok(ref)) {
                float y = py(ref, 0, hi, top, bottom);
                path.reset(); path.moveTo(left, y); path.lineTo(right, y);
                c.drawPath(path, dash);
            }
        }

        private void yGrid(Canvas c, float left, float right, float top, float bottom, double lo, double hi, String unit) {
            label.setTextAlign(Paint.Align.RIGHT);
            label.setColor(TEXT2);
            for (int i = 0; i <= 3; i++) {
                double v = lo + (hi - lo) * i / 3;
                float y = py(v, lo, hi, top, bottom);
                c.drawLine(left, y, right, y, grid);
                c.drawText(Math.round(v) + unit, left - 8 * density, y + 5 * density, label);
            }
        }

        private float py(double v, double lo, double hi, float top, float bottom) {
            return bottom - (float) ((v - lo) / (hi - lo)) * (bottom - top);
        }
    }

    // ---------- ตัวช่วยสไตล์ (ตามหน้า OAKHEN) ----------

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    private GradientDrawable round(int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h, weight);
        l.topMargin = top;
        return l;
    }

    private int dp(float v) { return (int) (v * density + 0.5f); }
}
