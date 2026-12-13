package com.oakhen.ex2dev;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * หน้าหลัก (HOME) ของจอรถ สไตล์ Tesla — ออกแบบใหม่ 12 ธ.ค. ตามแนว "Dark Mode (OLED)" (ui-ux-pro-max):
 *   พื้นดำสนิท · การ์ดเทาเข้ม #101113 · ตัวเลขใหญ่น้ำหนักบาง · ฟ้า Tesla #3E6AE1 เป็นสีเน้นสีเดียว · ระยะห่างตาราง 8dp
 *
 * ผัง (1920×968 ที่ 160dpi = 1dp ต่อ 1px · ใต้ y=968 เป็นแถบระบบรถ → SafeFrame เว้นให้อัตโนมัติ):
 *   ┌ การ์ดรถ 640 ─┐┌ การ์ดนำทาง 1176×456: เวลา/วันที่ใหญ่ · ช่องค้นหา (เปิด Maps) · บ้าน / ที่ทำงาน / ที่ชาร์จใกล้สุด ┐
 *   │ ความเร็ว เกียร์ ││                                                                                    │
 *   │ ภาพรถวาดเอง  │├ การ์ดแอป 1176×344: YouTube / Netflix / … (แตะ = เปิด · กดค้าง+แตะอีกตัว = แบ่งจอ)          ┤
 *   │ แบต % ระยะ   ││                                                                                    │
 *   └──────────────┘└────────────────────────────────────────────────────────────────────────────────────┘
 *   แถบล่าง 112: แอร์ [❄][−] 22.0° [+]  ·  [แอปทั้งหมด] [OAKHEN]  ·  ⏮ ⏯ ⏭
 *   ขอบขวาเว้น 56dp เพราะมีปุ่ม ☰ ลอยของเราที่ y≈360–440
 *
 * ประหยัดเครื่อง: redraw เฉพาะค่าที่เปลี่ยน (setIf/ GearView.set/ SocBar.set) · poll 1 วิ (หยุดตอน onPause)
 *   ไอคอนแอปโหลดนอก UI thread · animation ทั้งหมดอยู่ใน {@link HomeAnim} (transform/alpha เท่านั้น · จบแล้วหยุด · cancel+คืนค่าใน onPause
 *   · เคารพ ANIMATOR_DURATION_SCALE=0) · ข้อยกเว้นเดียวที่ต่อเนื่อง = พัลส์เบา ๆ ของแถบแบต/ชาร์จตอนกำลังชาร์จ (HomeAnim.Pulse)
 * เป็น HOME: Back ปิดแค่หน้ารวมแอป / ยกเลิกการเลือกแบ่งจอ · ห้ามยิง CATEGORY_HOME (จะวนกลับมาหน้านี้)
 */
public class TeslaHomeActivity extends Activity {
    // ---------- design tokens ----------
    static final int BG = 0xFF000000, SURFACE = 0xFF101113, FILL = 0xFF1C1D21, PRESS = 0xFF2C2E33, HAIR = 0xFF1F2024;
    static final int TXT = 0xFFF5F5F7, TXT2 = 0xFFA1A1AA, TXT3 = 0xFF5E616A;
    static final int ACC = 0xFF3E6AE1, ACC_TXT = 0xFF8AA6FF, OK = 0xFF30D158, WARN = 0xFFFFB020, BAD = 0xFFFF453A;
    static final int HOME_C = 0xFF5B8CFF, WORK_C = 0xFFFFB020, CHG_C = 0xFF30D158;

    static final int RANGE = 0x11400308;
    static final int SAFE_H = 968, SCREEN_H = 1080;   // แถบระบบรถกิน y 968–1080
    static final String MAPS = "com.google.android.apps.maps";
    static final String K_HOME = "tesla_nav_home", K_WORK = "tesla_nav_work";

    /** แอปที่ลงเพิ่ม เรียงตามที่ใช้บ่อยในรถ (ไม่ได้ลงไว้ = ข้าม) · ที่เหลืออยู่ในหน้า "แอปทั้งหมด" */
    static final String[] SHELF = {"com.google.android.youtube", "com.netflix.mediaclient", "com.disney.disneyplus",
            "com.google.android.apps.youtube.music", "org.smarttube.stable", MAPS};
    private static final int[] GEAR_VAL = {4, 2, 1, 8};   // P R N D

    static final String[] DAYS = {"อาทิตย์", "จันทร์", "อังคาร", "พุธ", "พฤหัสบดี", "ศุกร์", "เสาร์"};
    static final String[] MONTHS = {"มกราคม", "กุมภาพันธ์", "มีนาคม", "เมษายน", "พฤษภาคม", "มิถุนายน",
            "กรกฎาคม", "สิงหาคม", "กันยายน", "ตุลาคม", "พฤศจิกายน", "ธันวาคม"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private Typeface light, medium, regular;

    private TextView tvSoc, tvRange, tvSpeed, tvTemp, tvClock, tvDate, tvHomeSub, tvWorkSub, tvChgSub;
    private GearView gearView;
    private SocBar socBar;
    private View acBtn;
    private Ic acIcon;
    private Drawable acOnBg, acOffBg;
    private Boolean acOn;
    private float targetTemp = -1;
    private long tempSetAt;
    private boolean chargerBusy;

    private SafeFrame rootFrame;
    private LinearLayout shelf, appsPanel;
    private TextView shelfHint, panelBanner;
    private View shelfCancel;
    private long shelfLoadedAt;

    private ComponentName splitFirst;
    private String splitLabel;
    private final List<View> splitViews = new ArrayList<View>();

    // ---------- การ์ดนำทางสด / การ์ดเพลง / การ์ดรถหลายหน้า / โหมดสัตว์เลี้ยง / debug ----------
    static final String ACTION_DEBUG_HOME = "com.oakhen.ex2dev.DEBUG_HOME";   // extra page = car|charge|trip|music|apps
    static final int PAGE_CAR = 0, PAGE_CHARGE = 1, PAGE_TRIP = 2;

    private View navNormal, navLive, routeArt, navIconBox, navMapsBtn;
    private ImageView navIcon;
    private TextView tvNavDist, tvNavInstr, tvNavEta, tvNavRem, tvNavRemDist;
    private int navVer = -1;
    private Bitmap navIconShown;

    private FrameLayout carCard, carPageA, carPageCharge, carPageTrip;
    private CarStatusView carStatus;
    private ChargePanel chargePanel;
    private TripPanel tripPanel;
    private int carPage = PAGE_CAR;
    private boolean flipping, lastCharging, tripLoading;
    private long tripAt;

    private View appsCardView, musicCard, musicBackBtn, playBtn;
    private ArtView artView;
    private SeekView seekView;
    private TextView tvTitle, tvArtist, tvPos, tvDur;
    private MediaFeed.Music lastMusic;
    private int musicVer = -1, musicVerNow;
    private boolean musicShown, forceApps, dbgMusic, shownPlaying;

    private View petBtn;
    private TextView petLabel;
    private FrameLayout petIconHold;
    private Boolean petOn;
    private Drawable petOnBg, petOffBg;
    private BroadcastReceiver dbgRecv;

    // ---------- animation (HomeAnim) ----------
    private View navCardView, slotView, dockView;
    private boolean needEntrance = true;   // ตั้งใหม่ตอน onPause → onResume รอบถัดไปเล่น entrance (ไม่ใช่ทุก poll)
    private long lastEntranceAt;
    private ValueAnimator entranceAnim, heroAnim, flipAnim, navFade;
    private Boolean navOn;
    private HomeAnim.Counter cSoc, cRange, cSpeed, cTemp;
    private HomeAnim.Swap swDist, swInstr, swIcon;
    private HomeAnim.Pulse pulseSoc, pulseCharge;
    private final List<HomeAnim.Press> presses = new ArrayList<HomeAnim.Press>();
    private long shownSec = -1;

    private final Runnable tick = new Runnable() { public void run() { poll(); } };
    /** แถบเพลงเคลื่อนต่อเนื่อง ~10 fps ระหว่างเล่น (ตัวเลขเวลาเปลี่ยนเฉพาะเมื่อวินาทีเปลี่ยน) · จบเองเมื่อหยุด/ซ่อน/onPause */
    private final Runnable seekTick = new Runnable() { public void run() {
        MediaFeed.Music m = lastMusic;
        if (!running || !musicShown || m == null || !m.playing || m.durationMs <= 0 || seekView == null || seekView.dragging()) return;
        long pos = HomeAnim.predictPos(m.basePos, m.baseTime, SystemClock.elapsedRealtime(), m.speed, true, m.durationMs);
        seekView.set(pos, m.durationMs);
        if (HomeAnim.secChanged(shownSec, pos)) { shownSec = pos; setIf(tvPos, fmtTime(pos)); }
        ui.postDelayed(this, HomeAnim.SEEK_STEP);
    } };
    private final Runnable musicRefresh = new Runnable() { public void run() { if (running) poll(); } };
    private final Runnable splitTimeout = new Runnable() { public void run() { clearSplitPick(); } };

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // service กลับมาหลัง force-stop (DevService กันซ้ำด้วย flag started)
        try { startForegroundService(new Intent(this, DevService.class)); } catch (Throwable t) { Log.w("EX2Home", "startForegroundService", t); }
        try {
            buildUi();
        } catch (Throwable t) {
            // หน้าหลักเราพัง → ห้าม crash วน: โยนไปหน้าหลักตัวอื่นแล้วปิดตัวเอง
            Log.e("EX2Home", "buildUi failed → fallback to other HOME", t);
            if (!launchOtherHome()) {
                TextView e = new TextView(this);
                e.setText("OAKHEN: หน้าหลักเริ่มไม่ได้ และไม่พบหน้าหลักตัวอื่น");
                e.setTextColor(0xFFFFFFFF); e.setGravity(Gravity.CENTER);
                setContentView(e);
            } else finish();
        }
    }

    /** เปิดหน้าหลัก (HOME) ตัวอื่นที่ไม่ใช่ของเรา · true = เปิดแล้ว */
    private boolean launchOtherHome() {
        try {
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            for (ResolveInfo r : getPackageManager().queryIntentActivities(q, 0)) {
                if (r.activityInfo == null || getPackageName().equals(r.activityInfo.packageName)) continue;
                Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .setComponent(new ComponentName(r.activityInfo.packageName, r.activityInfo.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                Log.i("EX2Home", "other HOME: " + r.activityInfo.packageName + "/" + r.activityInfo.name);
                return true;
            }
        } catch (Throwable t) { Log.w("EX2Home", "launchOtherHome", t); }
        Log.w("EX2Home", "no other HOME found");
        return false;
    }

    private void buildUi() {
        light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        regular = Typeface.create("sans-serif", Typeface.NORMAL);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(0, dp(24), 0, 0);

        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.HORIZONTAL);
        main.setPadding(dp(32), 0, dp(56), 0);   // ขวา 56: ไม่ชนปุ่ม ☰ ลอย
        main.addView(carCard(), new LinearLayout.LayoutParams(dp(640), -1));
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.addView(navCard(), new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, dp(344));
        ap.topMargin = dp(16);
        FrameLayout slot = new FrameLayout(this);   // การ์ดแอป กับ การ์ดเพลง สลับกันในช่องเดียว
        appsCardView = appsCard();
        slot.addView(appsCardView, new FrameLayout.LayoutParams(-1, -1));
        musicCard = musicCard();
        musicCard.setVisibility(View.GONE);
        slot.addView(musicCard, new FrameLayout.LayoutParams(-1, -1));
        right.addView(slot, ap);
        slotView = slot;
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -1, 1f);
        rp.leftMargin = dp(16);
        main.addView(right, rp);
        root.addView(main, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-1, dp(112));
        dl.topMargin = dp(16);
        dockView = dock();
        root.addView(dockView, dl);

        rootFrame = new SafeFrame(this);
        rootFrame.setBackgroundColor(BG);
        rootFrame.addView(root, new FrameLayout.LayoutParams(-1, -1));
        rootFrame.full = true;   // แถบ Flyme ซ่อน → ใช้ความสูงเต็ม 1080 (dock ชิดล่างแทนแถบ)
        setContentView(rootFrame);
        initAnim();
        hideNav();
        loadShelf();
    }

    /** สร้างตัวช่วย animation หลัง view ครบ (ไม่แตะ logic ข้อมูล) */
    private void initAnim() {
        HomeAnim.Counter.Fmt whole = new HomeAnim.Counter.Fmt() { public String f(float v) { return String.valueOf(Math.round(v)); } };
        cSoc = new HomeAnim.Counter(tvSoc, whole, "--", HomeAnim.NUM_DUR, HomeAnim.NUM_DUR, 1f);
        cRange = new HomeAnim.Counter(tvRange, whole, "--", HomeAnim.NUM_DUR, HomeAnim.NUM_DUR, 1f);
        cSpeed = new HomeAnim.Counter(tvSpeed, whole, "--", HomeAnim.NUM_DUR, HomeAnim.NUM_FAST_DUR, 1f);   // เปลี่ยนถี่ = tween สั้น 180ms
        cTemp = new HomeAnim.Counter(tvTemp, new HomeAnim.Counter.Fmt() { public String f(float v) { return String.format(Locale.US, "%.1f°", v); } },
                "--°", HomeAnim.NUM_DUR, HomeAnim.NUM_DUR, 0.05f);
        swDist = new HomeAnim.Swap(tvNavDist, new HomeAnim.Swap.Setter() { public void apply(Object o) { tvNavDist.setText((String) o); } }, 1500, dp(12));
        swInstr = new HomeAnim.Swap(tvNavInstr, new HomeAnim.Swap.Setter() { public void apply(Object o) { tvNavInstr.setText((String) o); } }, 500, dp(12));
        swIcon = new HomeAnim.Swap(navIcon, new HomeAnim.Swap.Setter() { public void apply(Object o) {
            if (o != null) navIcon.setImageBitmap((Bitmap) o);
            else navIcon.setImageDrawable(new Ic(Ic.NAV, ACC_TXT));   // ไม่มีไอคอนจาก Maps → ลูกศรเส้นของเรา
        } }, 500, dp(12));
        pulseSoc = new HomeAnim.Pulse(socBar);
        pulseCharge = new HomeAnim.Pulse(chargePanel);
    }

    /** ใส่ press feedback (ย่อ 0.96 + เข้มลง) ให้ปุ่ม/การ์ดที่กดได้ · listener คืน false → click/long-click/split-pick เหมือนเดิม */
    private <T extends View> T pr(T v) { presses.add(HomeAnim.pressable(v)); return v; }
    private <T extends View> T prCard(T v) { presses.add(HomeAnim.pressable(v, false)); return v; }

    /** หน้าหลัก: Back ปิดแค่หน้ารวมแอป/ยกเลิกการเลือกแบ่งจอ ไม่ปิดตัวเอง */
    @Override public void onBackPressed() {
        if (appsPanel != null) { closeApps(); return; }
        clearSplitPick();
    }

    /** กดหน้าหลักซ้ำตอนอยู่หน้านี้ = ปิดหน้ารวมแอป + ยกเลิกการเลือก */
    /** ซ่อนแถบ Flyme เฉพาะหน้านี้ (flag ต่อหน้าต่าง → ออกจากหน้านี้แถบกลับเอง) · ปัดจากขอบล่างแล้วแถบโผล่ชั่วคราวได้ (STICKY) */
    private void hideNav() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } catch (Throwable t) { Log.w("EX2Home", "hideNav", t); }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideNav();
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); closeApps(); clearSplitPick(); }

    @Override protected void onResume() {
        super.onResume();
        running = true;
        registerDebugHome();
        ui.removeCallbacks(tick);
        poll();
        if (System.currentTimeMillis() - shelfLoadedAt > 5 * 60 * 1000) loadShelf();   // เผื่อเพิ่งลงแอปใหม่
        if (needEntrance) {   // เปิดใหม่/กลับมาจากแอปอื่น (onPause → onResume) · ไม่ซ้ำถ้า onResume ถี่ภายใน ~1 วิ
            needEntrance = false;
            long now = SystemClock.uptimeMillis();
            if (carCard != null && HomeAnim.shouldEntrance(lastEntranceAt, now, HomeAnim.ENTRANCE_GAP) && HomeAnim.enabled(this)) {
                lastEntranceAt = now;
                HomeAnim.cancel(entranceAnim);
                entranceAnim = HomeAnim.entrance(new View[]{carCard, navCardView, slotView, dockView}, carImage, dp(24));
                entranceAnim.start();
            }
        }
    }

    @Override protected void onPause() {
        running = false;
        ui.removeCallbacks(tick);
        ui.removeCallbacks(musicRefresh);
        unregisterDebugHome();
        cancelAnims();
        dbgMusic = false;
        needEntrance = true;
        super.onPause();
    }

    /** ยกเลิก animation ทุกตัว + คืนค่า alpha/scale/translation/rotationY (ValueAnimator.cancel = snap ปลายทาง) · พัลส์หยุด · ticker แถบเพลงหยุด */
    private void cancelAnims() {
        ui.removeCallbacks(seekTick);
        HomeAnim.cancel(entranceAnim); entranceAnim = null;
        HomeAnim.cancel(heroAnim); heroAnim = null;
        HomeAnim.cancel(flipAnim); flipAnim = null;
        HomeAnim.cancel(navFade); navFade = null;
        if (flipping) { flipping = false; applyCarPage(); }   // ไม่ค้างกลางการพลิก (ปกติ end ของ flip จัดการแล้ว)
        if (cSoc != null) { cSoc.reset(); cRange.reset(); cSpeed.reset(); cTemp.reset(); }
        if (swDist != null) { swDist.finish(); swInstr.finish(); swIcon.finish(); }
        if (socBar != null) socBar.finish();
        if (gearView != null) gearView.finish();
        if (artView != null) artView.finish();
        if (pulseSoc != null) { pulseSoc.stop(); pulseCharge.stop(); }
        for (int i = presses.size() - 1; i >= 0; i--) {
            HomeAnim.Press p = presses.get(i);
            p.reset();
            if (p.v.getWindowToken() == null) presses.remove(i);   // วิวที่ถูกถอดแล้ว (ไอคอนแอปเก่า) ไม่ต้องจำต่อ
        }
        HomeAnim.settle(carCard, navCardView, slotView, dockView, carImage);
        if (appsPanel != null) { appsPanel.animate().cancel(); appsPanel.setAlpha(1f); }
    }

    // =====================================================================================
    // การ์ดรถ: ความเร็ว + เกียร์ · ภาพรถ · แบต + ระยะ
    // =====================================================================================
    private CarImage carImage;
    private CarView carView;
    private LinearLayout chipRow;          // ชิปสถานะรถ (ประตู/ยาง/หน้าต่าง) เหนือแถวแบต — ใช้เมื่อโชว์ภาพรถจริงเท่านั้น
    private int chipVer = -1;              // VehicleStatus.version() ที่สร้างชิปไว้ล่าสุด (-1 = ต้องสร้างใหม่)
    private String chipKey = "";

    private View carCard() {
        FrameLayout card = new FrameLayout(this);
        card.setBackground(round(SURFACE, 28));
        carCard = card;
        carPageA = new FrameLayout(this);   // หน้า A (ปกติ) — หน้าชาร์จ/สรุปทริปเป็นพี่น้องกัน สลับด้วย setCarPage
        card.addView(carPageA, new FrameLayout.LayoutParams(-1, -1));
        carImage = new CarImage(this);
        carImage.setVisibility(View.GONE);   // โหลดภาพ EX2 จริงสำเร็จแล้วค่อยโชว์ (ไม่สำเร็จ = ใช้ CarView วาดเองเหมือนเดิม)
        carPageA.addView(carImage, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        carPageA.addView(p, new FrameLayout.LayoutParams(-1, -1));
        p.setPadding(dp(32), dp(32), dp(32), dp(32));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout spd = new LinearLayout(this);
        spd.setOrientation(LinearLayout.HORIZONTAL);
        spd.setGravity(Gravity.BOTTOM);
        tvSpeed = text("--", 96, TXT, light);
        spd.addView(tvSpeed);
        TextView unit = text("กม./ชม.", 22, TXT2, regular);
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(-2, -2);
        ul.leftMargin = dp(12); ul.bottomMargin = dp(16);
        spd.addView(unit, ul);
        top.addView(spd, new LinearLayout.LayoutParams(0, -2, 1f));
        gearView = new GearView(this, medium);
        top.addView(gearView, new LinearLayout.LayoutParams(dp(248), dp(72)));
        p.addView(top, new LinearLayout.LayoutParams(-1, dp(120)));

        carView = new CarView(this);
        FrameLayout carBox = new FrameLayout(this);   // CarStatusView โปร่งใสทับภาพรถ (ไม่รับสัมผัส → แตะการ์ดเพื่อพลิกหน้าได้)
        carBox.addView(carView, new FrameLayout.LayoutParams(-1, -1));
        carStatus = new CarStatusView(this);
        carBox.addView(carStatus, new FrameLayout.LayoutParams(-1, -1));
        p.addView(carBox, new LinearLayout.LayoutParams(-1, 0, 1f));

        chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        chipRow.setVisibility(View.GONE);   // ไม่มีอะไรผิดปกติ/ไม่ใช้ภาพจริง = ไม่กินพื้นที่
        LinearLayout.LayoutParams chl = new LinearLayout.LayoutParams(-1, -2);
        chl.bottomMargin = dp(12);
        p.addView(chipRow, chl);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.BOTTOM);
        tvSoc = text("--", 64, TXT, light);
        row.addView(tvSoc);
        TextView pct = text("%", 28, TXT2, regular);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-2, -2);
        pl.leftMargin = dp(4); pl.bottomMargin = dp(10);
        row.addView(pct, pl);
        row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        tvRange = text("--", 64, TXT, light);
        row.addView(tvRange);
        TextView km = text("กม.", 24, TXT2, regular);
        LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-2, -2);
        kl.leftMargin = dp(10); kl.bottomMargin = dp(10);
        row.addView(km, kl);
        p.addView(row);

        socBar = new SocBar(this);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, dp(12));
        bl.topMargin = dp(16);
        p.addView(socBar, bl);

        LinearLayout lab = new LinearLayout(this);
        lab.setOrientation(LinearLayout.HORIZONTAL);
        lab.addView(text("แบตเตอรี่", 18, TXT2, regular));
        lab.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        lab.addView(text("ระยะวิ่งเหลือ", 18, TXT2, regular));
        LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-1, -2);
        ll.topMargin = dp(12);
        p.addView(lab, ll);
        loadCarImage();

        chargePanel = new ChargePanel(this);
        carPageCharge = panelPage(chargePanel);
        carPageCharge.setVisibility(View.GONE);
        card.addView(carPageCharge, new FrameLayout.LayoutParams(-1, -1));
        tripPanel = new TripPanel(this);
        carPageTrip = panelPage(tripPanel);
        carPageTrip.setVisibility(View.GONE);
        card.addView(carPageTrip, new FrameLayout.LayoutParams(-1, -1));
        card.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { setCarPage(nextCarPage(), true); } });
        prCard(card);   // ย่อเล็กน้อยตอนกด (ไม่หรี่ — กำลังจะพลิก)
        return card;
    }

    /** หน้ารองของการ์ดรถ: panel กลางการ์ด (ขนาดตามที่ panel แนะนำ) + คำใบ้แตะเพื่อสลับ */
    private FrameLayout panelPage(View panel) {
        FrameLayout f = new FrameLayout(this);
        f.addView(panel, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        TextView hint = text("แตะเพื่อสลับหน้า", 18, TXT2, regular);
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hp.bottomMargin = dp(32);
        f.addView(hint, hp);
        return f;
    }

    /** ลำดับหน้า: รถ → สรุปทริป → (ถ้ากำลังชาร์จ: ชาร์จ) → รถ */
    private int nextCarPage() {
        if (carPage == PAGE_CAR) return PAGE_TRIP;
        if (carPage == PAGE_TRIP) return lastCharging ? PAGE_CHARGE : PAGE_CAR;
        return PAGE_CAR;
    }

    /** สลับหน้าการ์ดรถ · animate = พลิก rotationY ~400ms สองครึ่ง (HomeAnim.flip) เฉพาะตอนสลับ (ไม่วนตลอด) */
    private void setCarPage(int page, boolean animate) {
        if (carCard == null) return;
        if (page == carPage && !flipping) return;
        carPage = page;
        if (!animate || !running || !HomeAnim.enabled(this)) {
            HomeAnim.cancel(flipAnim);   // snap: ครึ่งหลังของการพลิกที่ค้างจะ apply หน้าล่าสุดเอง
            flipAnim = null;
            carCard.setRotationY(0);
            flipping = false;
            applyCarPage();
            return;
        }
        if (flipping) return;   // กำลังพลิก: จังหวะกลางจะใช้ carPage ล่าสุดเอง
        HomeAnim.cancel(entranceAnim);   // entrance ของการ์ดรถต้องจบก่อน (กัน alpha/translation ค้างซ้อนกับการพลิก)
        entranceAnim = null;
        flipping = true;
        flipAnim = HomeAnim.flip(carCard, HomeAnim.FLIP_DUR,
                new Runnable() { public void run() { applyCarPage(); } },
                new Runnable() { public void run() { flipping = false; flipAnim = null; } });
        flipAnim.start();
    }

    /** แสดงเฉพาะหน้าที่เลือก */
    private void applyCarPage() {
        if (carPageA == null) return;
        carPageA.setVisibility(carPage == PAGE_CAR ? View.VISIBLE : View.GONE);
        carPageCharge.setVisibility(carPage == PAGE_CHARGE ? View.VISIBLE : View.GONE);
        carPageTrip.setVisibility(carPage == PAGE_TRIP ? View.VISIBLE : View.GONE);
        if (carPage == PAGE_CHARGE) chargePanel.update();
        if (carPage == PAGE_TRIP) loadTrip();
        if (carPage == PAGE_CAR) { VehicleStatus.refresh(getApplicationContext()); updateCarStatus(); }
        updatePulse();
    }

    /** พัลส์แถบชาร์จเฉพาะตอนชาร์จจริง + หน้านั้นแสดงอยู่ + หน้านี้อยู่บนจอ · นอกนั้นหยุดและคืน alpha 1 */
    private void updatePulse() {
        boolean ch = running && lastCharging;
        if (pulseSoc != null) pulseSoc.want(ch && carPage == PAGE_CAR);
        if (pulseCharge != null) pulseCharge.want(ch && carPage == PAGE_CHARGE);
    }

    /** สถานะรถ: ภาพจริง = ซ่อนจุด CarStatusView แล้วใช้ชิปข้อความเหนือแถวแบต · ภาพวาดเอง = จุดบน CarView เหมือนเดิม */
    private void updateCarStatus() {
        if (carStatus == null || chipRow == null) return;
        boolean real = carImage != null && carImage.getVisibility() == View.VISIBLE;
        if (!real) {
            carStatus.setVisibility(View.VISIBLE);
            if (chipRow.getVisibility() != View.GONE) { chipRow.removeAllViews(); chipRow.setVisibility(View.GONE); }
            chipVer = -1;
            carStatus.update();
            return;
        }
        carStatus.setVisibility(View.GONE);
        int v = VehicleStatus.version();
        if (v == chipVer) return;   // snapshot ไม่เปลี่ยน → ไม่สร้างใหม่
        chipVer = v;
        buildChips(StatusChips.all(VehicleStatus.get()));
    }

    /** สร้างชิปแถวเดียว: ใส่ได้เท่าที่พอดีความกว้าง (ตัวอักษร >= 18sp) ที่เหลือรวมเป็น "+N" · เรียงตามความรุนแรงมาแล้ว */
    private void buildChips(java.util.List<StatusChips.Chip> all) {
        int avail = chipRow.getWidth() > 0 ? chipRow.getWidth() : dp(576);
        int gap = dp(8);
        java.util.List<TextView> views = new java.util.ArrayList<TextView>();
        java.util.List<StatusChips.Chip> shown = new java.util.ArrayList<StatusChips.Chip>();
        int used = 0;
        int max = Math.min(all.size(), StatusChips.MAX_CHIPS);
        for (int i = 0; i < max; i++) {
            TextView t = chipView(all.get(i));
            t.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            int w = t.getMeasuredWidth() + (views.isEmpty() ? 0 : gap);
            boolean more = i < all.size() - 1;
            int reserve = more ? dp(64) + gap : 0;   // เผื่อที่ให้ชิป "+N"
            if (!views.isEmpty() && used + w + reserve > avail) break;
            views.add(t); shown.add(all.get(i)); used += w;
        }
        if (all.size() > shown.size()) {
            int rest = all.size() - shown.size();
            StatusChips.Chip more = new StatusChips.Chip("+" + rest, VehicleStatus.LV_NONE);
            views.add(chipView(more)); shown.add(more);
        }
        String key = StatusChips.key(shown);
        if (key.equals(chipKey) && (chipRow.getChildCount() > 0) == !shown.isEmpty()) return;
        chipKey = key;
        chipRow.removeAllViews();
        for (int i = 0; i < views.size(); i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(40));
            if (i > 0) lp.leftMargin = gap;
            chipRow.addView(views.get(i), lp);
        }
        chipRow.setVisibility(views.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private TextView chipView(StatusChips.Chip c) {
        int col = c.level == VehicleStatus.LV_BAD ? 0xFFFF453A : c.level == VehicleStatus.LV_WARN ? 0xFFFFB020
                : c.level == VehicleStatus.LV_INFO ? 0xFF64B5F6 : TXT2;
        TextView t = text(c.text, 18, col, medium);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), 0, dp(14), 0);
        t.setBackground(round((col & 0x00FFFFFF) | 0x33000000, 20));
        return t;
    }

    /** โหลดสรุปทริปนอก UI thread (อ่านไฟล์) · ไม่ซ้อน */
    private void loadTrip() {
        if (tripLoading) return;
        tripLoading = true;
        tripAt = System.currentTimeMillis();
        final Context app = getApplicationContext();
        new Thread(new Runnable() { public void run() {
            final TripSummary.Result r = TripPanel.load(app);
            ui.post(new Runnable() { public void run() {
                tripLoading = false;
                if (!isFinishing() && tripPanel != null) tripPanel.set(r);
            } });
        } }, "ex2-home-trip").start();
    }

    /** ภาพรถ EX2 จริงจาก assets/oakhen/ex2_card.png (ไม่ใส่ใน git · build_oakhen.sh ฝังให้ถ้ามีไฟล์) · โหลดนอก UI thread · ล้มเหลว = คง CarView เดิม */
    private void loadCarImage() {
        final android.content.res.AssetManager am = getAssets();
        final int reqW = dp(640), reqH = dp(815);
        new Thread(new Runnable() { public void run() {
            Bitmap bm = null;
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                java.io.InputStream in = am.open("oakhen/ex2_card.png");
                try { BitmapFactory.decodeStream(in, null, o); } finally { in.close(); }
                int ss = 1;
                while (o.outWidth / (ss * 2) >= reqW && o.outHeight / (ss * 2) >= reqH) ss *= 2;
                o.inJustDecodeBounds = false;
                o.inSampleSize = ss;
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                in = am.open("oakhen/ex2_card.png");
                try { bm = BitmapFactory.decodeStream(in, null, o); } finally { in.close(); }
            } catch (Throwable t) { Log.i("EX2Home", "ไม่มีภาพรถ EX2 (ใช้ภาพวาดเอง): " + t); }
            final Bitmap res = bm;
            if (res == null) return;
            ui.post(new Runnable() { public void run() {
                if (isFinishing() || carImage == null) return;
                carImage.setBitmap(res);
                carImage.setVisibility(View.VISIBLE);
                if (running && (entranceAnim == null || !entranceAnim.isRunning()) && HomeAnim.enabled(TeslaHomeActivity.this)) {   // ภาพโผล่หลัง entrance จบ: fade + scale 1.04→1
                    HomeAnim.cancel(heroAnim);
                    heroAnim = HomeAnim.heroIn(carImage);
                    heroAnim.start();
                }
                if (carView != null) carView.setVisibility(View.INVISIBLE);   // INVISIBLE ไม่ใช่ GONE: คงตำแหน่งตัวเลขแบต/ระยะ
                chipVer = -1;
                updateCarStatus();
            } });
        } }, "ex2-home-img").start();
    }

    // =====================================================================================
    // การ์ดนำทาง (แอปไม่มี Maps SDK → ทางลัดเข้า Google Maps แทนแผนที่ปลอม)
    // =====================================================================================
    private View navCard() {
        FrameLayout f = new FrameLayout(this);
        navCardView = f;
        f.setBackground(round(SURFACE, 28));
        routeArt = new RouteArt(this);
        f.addView(routeArt, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout c = new LinearLayout(this);
        navNormal = c;
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(32), dp(32), dp(32), dp(32));
        tvClock = text("--:--", 88, TXT, light);
        c.addView(tvClock);
        tvDate = text("", 24, TXT2, regular);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(-2, -2);
        dl.topMargin = dp(4);
        c.addView(tvDate, dl);
        c.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1f));

        // ช่องค้นหา → เปิด Google Maps
        LinearLayout search = new LinearLayout(this);
        search.setOrientation(LinearLayout.HORIZONTAL);
        search.setGravity(Gravity.CENTER_VERTICAL);
        search.setPadding(dp(28), 0, dp(28), 0);
        search.setBackground(pressBg(FILL, PRESS, 44));
        search.addView(icon(Ic.SEARCH, TXT2), new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView st = text("ค้นหาปลายทาง", 26, TXT2, regular);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, -2, 1f);
        sl.leftMargin = dp(20);
        search.addView(st, sl);
        search.addView(text("Google Maps", 18, TXT2, regular));
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(dp(30), dp(30));
        nl.leftMargin = dp(14);
        search.addView(icon(Ic.NAV, ACC_TXT), nl);
        search.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openMaps(); } });
        pr(search);
        c.addView(search, new LinearLayout.LayoutParams(-1, dp(88)));

        // ทางลัด 3 ปุ่ม
        LinearLayout q = new LinearLayout(this);
        q.setOrientation(LinearLayout.HORIZONTAL);
        String home = Prefs.of(this).getString(K_HOME, "");
        String work = Prefs.of(this).getString(K_WORK, "");
        TextView[] sub = new TextView[1];
        q.addView(quick(Ic.HOME, HOME_C, "กลับบ้าน", subFor(home), sub, new View.OnClickListener() {
            public void onClick(View v) { goPlace(K_HOME, "บ้าน"); } }, new View.OnLongClickListener() {
            public boolean onLongClick(View v) { editPlace(K_HOME, "บ้าน"); return true; } }), qlp(0));
        tvHomeSub = sub[0];
        q.addView(quick(Ic.WORK, WORK_C, "ที่ทำงาน", subFor(work), sub, new View.OnClickListener() {
            public void onClick(View v) { goPlace(K_WORK, "ที่ทำงาน"); } }, new View.OnLongClickListener() {
            public boolean onLongClick(View v) { editPlace(K_WORK, "ที่ทำงาน"); return true; } }), qlp(16));
        tvWorkSub = sub[0];
        q.addView(quick(Ic.BOLT, CHG_C, "ที่ชาร์จใกล้สุด", "สถานีชาร์จ EV", sub, new View.OnClickListener() {
            public void onClick(View v) { goCharger(); } }, null), qlp(16));
        tvChgSub = sub[0];
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(-1, dp(104));
        qp.topMargin = dp(16);
        c.addView(q, qp);

        f.addView(c, new FrameLayout.LayoutParams(-1, -1));
        navLive = navLiveView();
        navLive.setVisibility(View.GONE);
        f.addView(navLive, new FrameLayout.LayoutParams(-1, -1));
        return f;
    }

    /** มุมมองนำทางสด (แทนเวลา/ค้นหา/ทางลัด ตอน NavFeed.nav().active) · สลับด้วย setVisibility เมื่อ version เปลี่ยนเท่านั้น */
    private View navLiveView() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(32), dp(32), dp(32), dp(32));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout box = new FrameLayout(this);
        navIconBox = box;
        box.setBackground(round(FILL, 36));
        navIcon = new ImageView(this);
        navIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        navIcon.setPadding(dp(24), dp(24), dp(24), dp(24));
        box.addView(navIcon, new FrameLayout.LayoutParams(-1, -1));
        top.addView(box, new LinearLayout.LayoutParams(dp(216), dp(216)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        tvNavDist = text("--", 112, TXT, light);
        tvNavDist.setSingleLine(true);
        col.addView(tvNavDist, new LinearLayout.LayoutParams(-1, -2));
        tvNavInstr = text("", 36, TXT, medium);
        tvNavInstr.setMaxLines(2);
        tvNavInstr.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.topMargin = dp(12);
        col.addView(tvNavInstr, il);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -1, 1f);
        cl.leftMargin = dp(32);
        top.addView(col, cl);

        navMapsBtn = pill(Ic.NAV, "เปิด Maps", new View.OnClickListener() { public void onClick(View v) { openMaps(); } });
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(-2, dp(72));
        mp.leftMargin = dp(24);
        mp.gravity = Gravity.TOP;
        top.addView(navMapsBtn, mp);
        c.addView(top, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] out = new TextView[1];
        row.addView(navStat("ถึงเมื่อ", out), qlp(0));
        tvNavEta = out[0];
        row.addView(navStat("เวลาที่เหลือ", out), qlp(16));
        tvNavRem = out[0];
        row.addView(navStat("ระยะที่เหลือ", out), qlp(16));
        tvNavRemDist = out[0];
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(120));
        rp.topMargin = dp(16);
        c.addView(row, rp);
        return c;
    }

    private View navStat(String label, TextView[] out) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(24), 0, dp(24), 0);
        b.setBackground(round(FILL, 24));
        b.addView(text(label, 18, TXT2, regular));
        TextView v = text("--", 40, TXT, light);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams vl = new LinearLayout.LayoutParams(-1, -2);
        vl.topMargin = dp(6);
        b.addView(v, vl);
        out[0] = v;
        return b;
    }

    /** ใส่ข้อมูลนำทางลงมุมมองสด (เรียกเมื่อ NavFeed.version เปลี่ยนเท่านั้น) · ข้อความ/ไอคอนสลับด้วย HomeAnim.Swap · navNormal↔navLive crossfade */
    private void applyNav(NavFeed.Nav n) {
        boolean on = n != null && n.active;
        if (on) {   // ใส่ข้อมูลก่อนสลับหน้า: ตอน navLive ยังซ่อนอยู่ Swap จะตั้งค่าทันที (ไม่เล่นซ้อนกับ crossfade)
            swDist.to(n.distance.length() == 0 ? "--" : n.distance);
            swInstr.to(n.instruction == null ? "" : n.instruction);
            setIf(tvNavEta, n.eta.length() == 0 ? "--" : n.eta);
            setIf(tvNavRem, n.remaining.length() == 0 ? "--" : n.remaining);
            setIf(tvNavRemDist, n.remainDist.length() == 0 ? "--" : n.remainDist);
            if (n.icon != navIconShown) {
                navIconShown = n.icon;
                swIcon.to(n.icon);
            }
        }
        setNavState(on);
    }

    /** สลับการ์ดนำทางปกติ ↔ นำทางสด ด้วย crossfade (ไม่ animate ถ้าไม่อยู่บนจอ/ปิด animation) */
    private void setNavState(boolean on) {
        if (navOn != null && navOn.booleanValue() == on) return;
        boolean first = navOn == null;
        navOn = on;
        HomeAnim.cancel(navFade);   // snap ของรอบก่อนให้เสร็จ
        navFade = null;
        View[] in = on ? new View[]{navLive} : new View[]{navNormal, routeArt};
        View[] out = on ? new View[]{navNormal, routeArt} : new View[]{navLive};
        if (first || !running || !HomeAnim.enabled(this) || navCardView == null || !navCardView.isShown()) {
            for (View v : in) { v.setAlpha(1f); v.setVisibility(View.VISIBLE); }
            for (View v : out) { v.setAlpha(1f); v.setVisibility(View.GONE); }
            return;
        }
        navFade = HomeAnim.crossfade(in, out, HomeAnim.FADE_DUR);
        navFade.start();
    }

    private LinearLayout.LayoutParams qlp(int leftDp) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(0, -1, 1f);
        l.leftMargin = dp(leftDp);
        return l;
    }

    private String subFor(String addr) { return addr == null || addr.length() == 0 ? "แตะเพื่อตั้งค่า" : addr; }

    private View quick(int kind, int color, String title, String subText, TextView[] outSub,
                       View.OnClickListener click, View.OnLongClickListener longClick) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(20), 0, dp(20), 0);
        b.setBackground(pressBg(FILL, PRESS, 24));
        FrameLayout dot = new FrameLayout(this);
        dot.setBackground(round((color & 0x00FFFFFF) | 0x29000000, 28));
        dot.addView(icon(kind, color), new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
        b.addView(dot, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(title, 26, TXT, medium));
        TextView s = text(subText, 17, TXT2, regular);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = dp(6);
        col.addView(s, sl);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, -2, 1f);
        cl.leftMargin = dp(16);
        b.addView(col, cl);
        outSub[0] = s;
        b.setOnClickListener(click);
        if (longClick != null) b.setOnLongClickListener(longClick);
        pr(b);
        return b;
    }

    private void openMaps() {
        try {
            startActivity(getPackageManager().getLaunchIntentForPackage(MAPS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Throwable t2) { toast("เปิดแผนที่ไม่ได้"); }
        }
    }

    /** บ้าน/ที่ทำงาน: ตั้งไว้แล้ว = นำทางทันที · ยังไม่ตั้ง = เปิดช่องตั้งค่า (กดค้าง = แก้) */
    private void goPlace(String key, String name) {
        String addr = Prefs.of(this).getString(key, "");
        if (addr == null || addr.length() == 0) { editPlace(key, name); return; }
        if (!NavHelper.navigateQuery(getApplicationContext(), addr)) toast("เปิด Google Maps ไม่ได้");
    }

    private void editPlace(final String key, final String name) {
        final EditText et = new EditText(this);
        et.setText(Prefs.of(this).getString(key, ""));
        et.setHint("ชื่อสถานที่ หรือที่อยู่ เช่น \"เซ็นทรัลเวิลด์\"");
        et.setSingleLine(true);
        et.setTextSize(24);
        int pad = dp(24);
        et.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("ตั้งค่า" + name)
                .setView(et)
                .setPositiveButton("บันทึก", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    savePlace(key, et.getText().toString().trim()); } })
                .setNeutralButton("ล้าง", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    savePlace(key, ""); } })
                .setNegativeButton("ยกเลิก", null)
                .show();
    }

    private void savePlace(String key, String v) {
        Prefs.of(this).edit().putString(key, v).apply();
        TextView s = K_HOME.equals(key) ? tvHomeSub : tvWorkSub;
        if (s != null) s.setText(subFor(v));
    }

    /** ที่ชาร์จใกล้สุด: NavHelper อาจรอ GPS ถึง 15 วิ → ทำนอก UI thread */
    private void goCharger() {
        if (chargerBusy) return;
        chargerBusy = true;
        tvChgSub.setText("กำลังหา…");
        final Context app = getApplicationContext();
        new Thread(new Runnable() { public void run() {
            String msg;
            try { msg = NavHelper.toNearestCharger(app); } catch (Throwable t) { msg = "หาที่ชาร์จไม่ได้"; }
            final String m = msg;
            ui.post(new Runnable() { public void run() {
                chargerBusy = false;
                tvChgSub.setText("สถานีชาร์จ EV");
                if (m != null && m.length() > 0) toast(m);
            } });
        } }, "ex2-home-charger").start();
    }

    // =====================================================================================
    // การ์ดแอป (แถบแอปที่ลงเพิ่ม)
    // =====================================================================================
    private View appsCard() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setBackground(round(SURFACE, 28));
        p.setPadding(dp(32), dp(24), dp(32), dp(24));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text("แอป", 26, TXT, medium));
        shelfHint = text("", 18, TXT2, regular);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(0, -2, 1f);
        hl.leftMargin = dp(20);
        head.addView(shelfHint, hl);
        musicBackBtn = pill(Ic.MUSIC, "เพลง", new View.OnClickListener() { public void onClick(View v) {
            clearSplitPick(); forceApps = false; dbgMusic = false; updateMusicVisibility(); } });
        musicBackBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams mbl = new LinearLayout.LayoutParams(-2, dp(64));
        mbl.rightMargin = dp(16);
        head.addView(musicBackBtn, mbl);
        shelfCancel = pill(Ic.CLOSE, "ยกเลิก", new View.OnClickListener() { public void onClick(View v) { clearSplitPick(); } });
        shelfCancel.setVisibility(View.GONE);
        head.addView(shelfCancel, new LinearLayout.LayoutParams(-2, dp(64)));
        p.addView(head, new LinearLayout.LayoutParams(-1, dp(64)));

        shelf = new LinearLayout(this);
        shelf.setOrientation(LinearLayout.HORIZONTAL);
        shelf.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, dp(224));
        sl.topMargin = dp(8);
        p.addView(shelf, sl);
        updateSplitUi();
        return p;
    }

    // =====================================================================================
    // การ์ดเพลง (MediaFeed) — สลับกับการ์ดแอปในช่องเดียวกัน · มีเพลง = โชว์การ์ดเพลง · ปุ่ม "แอป"/"เพลง" สลับกลับได้
    // =====================================================================================
    private View musicCard() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.HORIZONTAL);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setBackground(round(SURFACE, 28));
        p.setPadding(dp(32), dp(24), dp(32), dp(24));
        artView = new ArtView(this);
        p.addView(artView, new LinearLayout.LayoutParams(dp(216), dp(216)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout info = new LinearLayout(this);   // แตะชื่อเพลง = เปิดแอปเครื่องเล่น
        info.setOrientation(LinearLayout.VERTICAL);
        info.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { MediaFeed.openPlayer(getApplicationContext()); } });
        pr(info);
        tvTitle = text("", 34, TXT, medium);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(tvTitle, new LinearLayout.LayoutParams(-1, -2));
        tvArtist = text("", 22, TXT2, regular);
        tvArtist.setSingleLine(true);
        tvArtist.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = dp(8);
        info.addView(tvArtist, al);
        col.addView(info, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.addView(iconBtn(Ic.PREV, TXT, 40, FILL, new View.OnClickListener() { public void onClick(View v) {
            MediaFeed.prev(getApplicationContext()); ui.postDelayed(musicRefresh, 300); } }), new LinearLayout.LayoutParams(dp(96), dp(80)));
        FrameLayout pb = new FrameLayout(this);
        pb.setBackground(pressBg(ACC, 0xFF3358C0, 40));
        pb.addView(icon(Ic.PLAY, TXT), new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER));
        pb.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            MediaFeed.playPause(getApplicationContext()); ui.postDelayed(musicRefresh, 300); } });
        pr(pb);
        playBtn = pb;
        LinearLayout.LayoutParams pbl = new LinearLayout.LayoutParams(dp(120), dp(80));
        pbl.leftMargin = pbl.rightMargin = dp(16);
        ctl.addView(pb, pbl);
        ctl.addView(iconBtn(Ic.NEXT, TXT, 40, FILL, new View.OnClickListener() { public void onClick(View v) {
            MediaFeed.next(getApplicationContext()); ui.postDelayed(musicRefresh, 300); } }), new LinearLayout.LayoutParams(dp(96), dp(80)));
        ctl.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        ctl.addView(pill(Ic.GRID, "แอป", new View.OnClickListener() { public void onClick(View v) {
            forceApps = true; dbgMusic = false; updateMusicVisibility(); } }), new LinearLayout.LayoutParams(-2, dp(72)));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = dp(12);
        col.addView(ctl, cl);

        LinearLayout sk = new LinearLayout(this);
        sk.setOrientation(LinearLayout.HORIZONTAL);
        sk.setGravity(Gravity.CENTER_VERTICAL);
        tvPos = text("0:00", 18, TXT2, regular);
        tvPos.setGravity(Gravity.CENTER);
        sk.addView(tvPos, new LinearLayout.LayoutParams(dp(72), -2));
        seekView = new SeekView(this);
        seekView.listener = new SeekView.OnSeek() { public void onSeek(long ms) {
            MediaFeed.seekTo(getApplicationContext(), ms); ui.postDelayed(musicRefresh, 300); } };
        sk.addView(seekView, new LinearLayout.LayoutParams(0, dp(64), 1f));
        tvDur = text("--:--", 18, TXT2, regular);
        tvDur.setGravity(Gravity.CENTER);
        sk.addView(tvDur, new LinearLayout.LayoutParams(dp(72), -2));
        col.addView(sk, new LinearLayout.LayoutParams(-1, dp(64)));

        LinearLayout.LayoutParams cc = new LinearLayout.LayoutParams(0, -1, 1f);
        cc.leftMargin = dp(32);
        p.addView(col, cc);
        return p;
    }

    /** การ์ดเพลงแสดงเฉพาะเมื่อมี session (และไม่ได้เลือกแสดงแอป / ไม่ได้อยู่ระหว่างเลือกแบ่งจอ) · สลับด้วย setVisibility เมื่อสถานะเปลี่ยนเท่านั้น */
    private void updateMusicVisibility() {
        MediaFeed.Music m = lastMusic;
        boolean has = m != null && m.hasSession;
        if (!has) forceApps = false;   // เพลงหมด → รอบหน้าที่มีเพลงให้โชว์การ์ดเพลงเอง
        boolean want = dbgMusic || (has && !forceApps && splitFirst == null);
        if (musicBackBtn != null) {
            int vis = has && !want ? View.VISIBLE : View.GONE;
            if (musicBackBtn.getVisibility() != vis) musicBackBtn.setVisibility(vis);
        }
        if (want == musicShown) return;
        musicShown = want;
        musicCard.setVisibility(want ? View.VISIBLE : View.GONE);
        appsCardView.setVisibility(want ? View.GONE : View.VISIBLE);
        musicVer = -1;
        if (want) refreshMusic();
    }

    /** ใส่ข้อมูลเพลงลงการ์ด: ชื่อ/ปก/ปุ่มเล่น เฉพาะเมื่อ version เปลี่ยน · แถบเวลาทุกรอบ poll (ภายในวาดใหม่เฉพาะเมื่อวินาทีเปลี่ยน) */
    private void refreshMusic() {
        MediaFeed.Music m = lastMusic;
        if (m == null || !musicShown) return;
        if (musicVer != musicVerNow) {
            musicVer = musicVerNow;
            setIf(tvTitle, !m.hasSession ? "ไม่มีเพลงที่เล่น" : m.title.length() > 0 ? m.title : "ไม่ทราบชื่อเพลง");
            setIf(tvArtist, m.artist);
            artView.setArt(m.art);
            if (m.playing != shownPlaying || playBtn.getTag() == null) {
                shownPlaying = m.playing;
                playBtn.setTag(Boolean.TRUE);
                ((View) ((ViewGroup) playBtn).getChildAt(0)).setBackground(new Ic(m.playing ? Ic.PAUSE : Ic.PLAY, TXT));
            }
        }
        long dur = m.durationMs, pos = m.positionMs();
        seekView.set(pos, dur);
        shownSec = pos;
        setIf(tvPos, fmtTime(pos));
        setIf(tvDur, dur > 0 ? fmtTime(dur) : "--:--");
        ui.removeCallbacks(seekTick);   // เล่นอยู่ = แถบเคลื่อนต่อเนื่องระหว่าง poll · หยุด/ซ่อน/onPause = ticker จบเอง
        if (running && m.playing && dur > 0 && HomeAnim.enabled(this)) ui.postDelayed(seekTick, HomeAnim.SEEK_STEP);
    }

    static String fmtTime(long ms) {
        long s = Math.max(0, ms) / 1000, h = s / 3600, mi = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, mi, sec) : String.format(Locale.US, "%d:%02d", mi, sec);
    }

    // =====================================================================================
    // debug hook (emulator): am broadcast -a com.oakhen.ex2dev.DEBUG_HOME --es page car|charge|trip|music|apps
    // =====================================================================================
    private void registerDebugHome() {
        if (dbgRecv != null) return;
        dbgRecv = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                try {
                    if (Settings.Global.getInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 1) return;
                    debugPage(i.getStringExtra("page"));
                } catch (Throwable t) { Log.w("EX2Home", "debug recv"); }
            }
        };
        try { registerReceiver(dbgRecv, new IntentFilter(ACTION_DEBUG_HOME), "android.permission.DUMP", null); }   // ผู้ส่งต้องมี DUMP (shell มี) เหมือน NavFeed
        catch (Throwable t) { dbgRecv = null; Log.w("EX2Home", "registerDebugHome failed"); }
    }

    private void unregisterDebugHome() {
        if (dbgRecv == null) return;
        try { unregisterReceiver(dbgRecv); } catch (Throwable ignored) {}
        dbgRecv = null;
    }

    /** บังคับสลับหน้าชั่วคราว (เคลียร์เมื่อ onPause) */
    private void debugPage(String page) {
        if (page == null) return;
        if ("car".equals(page)) setCarPage(PAGE_CAR, false);
        else if ("charge".equals(page)) setCarPage(PAGE_CHARGE, false);
        else if ("trip".equals(page)) setCarPage(PAGE_TRIP, false);
        else if ("music".equals(page)) { clearSplitPick(); dbgMusic = true; forceApps = false; updateMusicVisibility(); }
        else if ("apps".equals(page)) { dbgMusic = false; forceApps = true; updateMusicVisibility(); }
        else return;
        if (running) { ui.removeCallbacks(musicRefresh); ui.post(musicRefresh); }   // ดึงข้อมูลรอบใหม่ทันที
    }

    private void loadShelf() {
        shelfLoadedAt = System.currentTimeMillis();
        final Context app = getApplicationContext();
        new Thread(new Runnable() { public void run() {   // ไอคอนโหลดช้าบนรถ → นอกเธรดหน้าจอ
            final List<Object[]> items = new ArrayList<Object[]>();
            PackageManager pm = app.getPackageManager();
            for (String pkg : SHELF) {
                try {
                    Intent li = pm.getLaunchIntentForPackage(pkg);
                    if (li == null || li.getComponent() == null) continue;
                    items.add(new Object[]{li.getComponent(), String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))), pm.getApplicationIcon(pkg)});
                } catch (Throwable ignored) {}
            }
            ui.post(new Runnable() { public void run() {
                if (isFinishing()) return;
                for (int i = splitViews.size() - 1; i >= 0; i--) if (splitViews.get(i).getParent() == shelf) splitViews.remove(i);
                shelf.removeAllViews();
                if (items.isEmpty()) {
                    TextView e = text("ยังไม่ได้ลงแอปในรายการ (YouTube, Netflix, Disney+ …) — ดูทั้งหมดที่ปุ่ม \"แอปทั้งหมด\"", 20, TXT2, regular);
                    shelf.addView(e);
                    return;
                }
                for (Object[] it : items)
                    shelf.addView(appTile((ComponentName) it[0], (String) it[1], (Drawable) it[2], 112, 22), new LinearLayout.LayoutParams(dp(184), -1));
            } });
        } }, "ex2-home-shelf").start();
    }

    /** ไอคอน + ชื่อ · แตะ = เปิด (หรือเป็นแอปที่สองของการแบ่งจอ) · กดค้าง = เลือกแอปแรกของการแบ่งจอ */
    private View appTile(final ComponentName cn, final String label, Drawable icon, int iconDp, int labelSp) {
        final FrameLayout f = new FrameLayout(this);
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(8), dp(8), dp(8), dp(8));
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageDrawable(icon);
        t.addView(iv, new LinearLayout.LayoutParams(dp(iconDp), dp(iconDp)));
        TextView tv = text(label, labelSp, TXT, regular);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = dp(12);
        t.addView(tv, tl);
        f.addView(t, new FrameLayout.LayoutParams(-1, -1));

        FrameLayout badge = new FrameLayout(this);   // ป้าย "แบ่งจอ" มุมขวาบนของแอปที่เลือก
        badge.setBackground(round(ACC, 20));
        badge.addView(icon(Ic.SPLIT, TXT), new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        badge.setVisibility(View.GONE);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP | Gravity.END);
        bp.topMargin = dp(8); bp.rightMargin = dp(8);
        f.addView(badge, bp);
        f.setTag(badge);
        f.setBackground(pressBg(0, PRESS, 24));

        f.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (splitFirst != null) {
                if (splitFirst.getPackageName().equals(cn.getPackageName())) { clearSplitPick(); return; }   // แตะตัวเดิม = ยกเลิก
                final List<ComponentName> pair = new ArrayList<ComponentName>();
                pair.add(splitFirst); pair.add(cn);
                clearSplitPick();
                closeApps();
                SplitScreen.launchSet(getApplicationContext(), pair);
                return;
            }
            closeApps();
            launch(cn);
        } });
        f.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) {
            clearSplitPick();
            splitFirst = cn;
            splitLabel = label;
            markSplit(f, true);
            updateSplitUi();
            ui.postDelayed(splitTimeout, 20000);   // ลืมเลือกตัวที่สอง = ยกเลิกเอง
            return true;
        } });
        if (splitFirst != null && splitFirst.equals(cn)) markSplit(f, true);
        pr(f);   // touch listener คืน false → click / long-click / split-pick ทำงานเหมือนเดิม
        return f;
    }

    private void markSplit(View tile, boolean on) {
        View badge = (View) tile.getTag();
        if (on) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(0x333E6AE1);
            g.setCornerRadius(dp(24));
            g.setStroke(dp(3), ACC);
            tile.setBackground(g);
            if (badge != null) badge.setVisibility(View.VISIBLE);
            if (!splitViews.contains(tile)) splitViews.add(tile);
        } else {
            tile.setBackground(pressBg(0, PRESS, 24));
            if (badge != null) badge.setVisibility(View.GONE);
        }
    }

    private void clearSplitPick() {
        ui.removeCallbacks(splitTimeout);
        for (View v : splitViews) markSplit(v, false);
        splitViews.clear();
        splitFirst = null;
        splitLabel = null;
        updateSplitUi();
    }

    /** ป้ายบอกสถานะการเลือกแบ่งจอ (การ์ดแอป + หน้ารวมแอป) */
    private void updateSplitUi() {
        boolean on = splitFirst != null;
        if (shelfHint != null) {
            shelfHint.setText(on ? "แบ่งจอกับ " + splitLabel + " — แตะแอปที่สอง" : "กดค้างแอปหนึ่ง แล้วแตะอีกแอป เพื่อแบ่งจอ");
            shelfHint.setTextColor(on ? ACC_TXT : TXT2);
            shelfHint.setTextSize(on ? 22 : 18);
            shelfHint.setTypeface(on ? medium : regular);
        }
        if (shelfCancel != null) shelfCancel.setVisibility(on ? View.VISIBLE : View.GONE);
        if (panelBanner != null) {
            panelBanner.setVisibility(on ? View.VISIBLE : View.GONE);
            if (on) panelBanner.setText("แบ่งจอกับ " + splitLabel + " — แตะแอปที่สองด้านล่าง");
        }
    }

    private void launch(ComponentName cn) {
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(cn)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (Throwable t) { toast("เปิดไม่ได้"); }
    }

    // =====================================================================================
    // หน้ารวมแอป (ของเราเอง ทึบ ไม่ใช่ launcher — ห้ามยิง CATEGORY_HOME)
    // =====================================================================================
    private void openApps() {
        if (appsPanel != null) return;
        final LinearLayout panel = new LinearLayout(this);
        appsPanel = panel;
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xFF050506);
        panel.setClickable(true);

        FrameLayout bar = new FrameLayout(this);
        bar.setPadding(dp(32), 0, dp(56), 0);
        LinearLayout tl = new LinearLayout(this);
        tl.setOrientation(LinearLayout.HORIZONTAL);
        tl.setGravity(Gravity.CENTER_VERTICAL);
        tl.addView(text("แอปทั้งหมด", 34, TXT, medium));
        TextView hint = text("แตะเพื่อเปิด · กดค้างเพื่อแบ่งจอ", 18, TXT2, regular);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(-2, -2);
        hl.leftMargin = dp(24);
        tl.addView(hint, hl);
        bar.addView(tl, new FrameLayout.LayoutParams(-2, -1, Gravity.START | Gravity.CENTER_VERTICAL));
        TextView oldHome = text("หน้าหลักเดิม", 20, TXT, medium);   // ทางถอย: เปิดหน้าหลักตัวอื่น (ไม่เปลี่ยนค่า default)
        oldHome.setGravity(Gravity.CENTER);
        oldHome.setPadding(dp(24), 0, dp(24), 0);
        oldHome.setBackground(pressBg(FILL, PRESS, 28));
        pr(oldHome);
        oldHome.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            if (!launchOtherHome()) Toast.makeText(TeslaHomeActivity.this, "ไม่พบหน้าหลักตัวอื่น", Toast.LENGTH_SHORT).show();
        } });
        FrameLayout.LayoutParams ohp = new FrameLayout.LayoutParams(-2, dp(56), Gravity.END | Gravity.CENTER_VERTICAL);
        ohp.rightMargin = dp(104);
        bar.addView(oldHome, ohp);
        View close = iconBtn(Ic.CLOSE, TXT, 36, FILL, new View.OnClickListener() { public void onClick(View v) { closeApps(); } });
        bar.addView(close, new FrameLayout.LayoutParams(dp(80), dp(80), Gravity.END | Gravity.CENTER_VERTICAL));
        panel.addView(bar, new LinearLayout.LayoutParams(-1, dp(112)));
        View line = new View(this);
        line.setBackgroundColor(HAIR);
        panel.addView(line, new LinearLayout.LayoutParams(-1, 1));

        panelBanner = text("", 22, ACC_TXT, medium);
        panelBanner.setGravity(Gravity.CENTER);
        panelBanner.setBackgroundColor(0x263E6AE1);
        panel.addView(panelBanner, new LinearLayout.LayoutParams(-1, dp(64)));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        final LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(32), dp(16), dp(56), dp(32));
        final TextView loading = text("กำลังโหลด…", 22, TXT2, regular);
        loading.setGravity(Gravity.CENTER);
        grid.addView(loading, new LinearLayout.LayoutParams(-1, dp(184)));
        sv.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        panel.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        updateSplitUi();

        rootFrame.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        if (HomeAnim.enabled(this)) {
            panel.setAlpha(0f);
            panel.animate().alpha(1f).setDuration(200).withLayer();   // transition สั้นเฉพาะตอนแตะ (onPause/closeApps cancel + คืน alpha 1)
        }

        final Context app = getApplicationContext();
        new Thread(new Runnable() { public void run() {
            final List<Object[]> items = new ArrayList<Object[]>();
            PackageManager pm = app.getPackageManager();
            for (ResolveInfo r : SplitScreen.launchables(app)) {
                try { items.add(new Object[]{new ComponentName(r.activityInfo.packageName, r.activityInfo.name), String.valueOf(r.loadLabel(pm)), r.loadIcon(pm)}); }
                catch (Throwable ignored) {}
            }
            ui.post(new Runnable() { public void run() {
                if (appsPanel != panel) return;   // ปิดไปก่อนโหลดเสร็จ
                grid.removeView(loading);
                LinearLayout row = null;
                int cols = 8;
                for (int i = 0; i < items.size(); i++) {
                    if (i % cols == 0) { row = new LinearLayout(TeslaHomeActivity.this); grid.addView(row, new LinearLayout.LayoutParams(-1, dp(184))); }
                    Object[] it = items.get(i);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
                    lp.leftMargin = lp.rightMargin = dp(4);
                    row.addView(appTile((ComponentName) it[0], (String) it[1], (Drawable) it[2], 88, 20), lp);
                }
                for (int k = items.size() % cols; k > 0 && k < cols; k++) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
                    lp.leftMargin = lp.rightMargin = dp(4);
                    row.addView(new View(TeslaHomeActivity.this), lp);
                }
                if (items.isEmpty()) grid.addView(text("ไม่พบแอป", 22, TXT2, regular));
            } });
        } }, "ex2-home-apps").start();
    }

    private void closeApps() {
        if (appsPanel == null) return;
        for (int i = splitViews.size() - 1; i >= 0; i--)   // ป้ายเลือกในหน้ารวมแอปหายไปพร้อมหน้า
            if (isInside(splitViews.get(i), appsPanel)) splitViews.remove(i);
        appsPanel.animate().cancel();
        rootFrame.removeView(appsPanel);
        appsPanel = null;
        panelBanner = null;
    }

    private static boolean isInside(View v, View parent) {
        for (Object p = v.getParent(); p instanceof View; p = ((View) p).getParent()) if (p == parent) return true;
        return false;
    }

    // =====================================================================================
    // แถบล่าง (dock): แอร์ · แอปทั้งหมด/OAKHEN · เพลง
    // =====================================================================================
    private View dock() {
        FrameLayout d = new FrameLayout(this);
        d.setPadding(dp(32), 0, dp(56), 0);

        LinearLayout ac = new LinearLayout(this);
        ac.setOrientation(LinearLayout.HORIZONTAL);
        ac.setGravity(Gravity.CENTER_VERTICAL);
        acOffBg = pressBg(FILL, PRESS, 24);
        GradientDrawable on = new GradientDrawable();
        on.setColor(0x333E6AE1);
        on.setCornerRadius(dp(24));
        on.setStroke(dp(2), ACC);
        acOnBg = on;
        acIcon = new Ic(Ic.SNOW, TXT2);
        FrameLayout acb = new FrameLayout(this);
        acb.setBackground(acOffBg);
        View acv = new View(this);
        acv.setBackground(acIcon);
        acb.addView(acv, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER));
        acb.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleAc(); } });
        pr(acb);
        acBtn = acb;
        ac.addView(acb, new LinearLayout.LayoutParams(dp(80), dp(80)));
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(dp(80), dp(80));
        ml.leftMargin = dp(16);
        ac.addView(iconBtn(Ic.MINUS, TXT, 36, FILL, new View.OnClickListener() { public void onClick(View v) { nudge(-0.5f); } }), ml);
        tvTemp = text("--°", 44, TXT, light);
        tvTemp.setGravity(Gravity.CENTER);
        ac.addView(tvTemp, new LinearLayout.LayoutParams(dp(168), -2));
        ac.addView(iconBtn(Ic.PLUS, TXT, 36, FILL, new View.OnClickListener() { public void onClick(View v) { nudge(0.5f); } }), new LinearLayout.LayoutParams(dp(80), dp(80)));
        d.addView(ac, new FrameLayout.LayoutParams(-2, -1, Gravity.START | Gravity.CENTER_VERTICAL));

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        mid.setGravity(Gravity.CENTER_VERTICAL);
        mid.addView(pill(Ic.GRID, "แอปทั้งหมด", new View.OnClickListener() { public void onClick(View v) { openApps(); } }), new LinearLayout.LayoutParams(-2, dp(72)));
        LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-2, dp(72));
        ol.leftMargin = dp(16);
        mid.addView(pill(Ic.GEAR, "OAKHEN", new View.OnClickListener() { public void onClick(View v) {   // หน้า OAKHEN (มีทางเข้าหน้าตั้งค่ารถเดิมอยู่ข้างใน)
            try { startActivity(new Intent(TeslaHomeActivity.this, SettingsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
        } }), ol);
        d.addView(mid, new FrameLayout.LayoutParams(-2, -1, Gravity.CENTER));

        LinearLayout mu = new LinearLayout(this);
        mu.setOrientation(LinearLayout.HORIZONTAL);
        mu.setGravity(Gravity.CENTER_VERTICAL);
        mu.addView(mediaBtn(Ic.PREV, KeyEvent.KEYCODE_MEDIA_PREVIOUS), new LinearLayout.LayoutParams(dp(96), dp(80)));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(96), dp(80));
        pp.leftMargin = pp.rightMargin = dp(8);
        mu.addView(mediaBtn(Ic.PLAYPAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), pp);
        mu.addView(mediaBtn(Ic.NEXT, KeyEvent.KEYCODE_MEDIA_NEXT), new LinearLayout.LayoutParams(dp(96), dp(80)));
        d.addView(mu, new FrameLayout.LayoutParams(-2, -1, Gravity.END | Gravity.CENTER_VERTICAL));

        // โหมดสัตว์เลี้ยง: pill กว้างคงที่ 320 (ข้อความสลับเปิด/ปิดไม่ทำให้ปุ่มอื่นขยับ) วางชิดซ้ายของปุ่มเพลง (กว้าง 96*3+16=304 + เว้น 24)
        LinearLayout pet = new LinearLayout(this);
        pet.setOrientation(LinearLayout.HORIZONTAL);
        pet.setGravity(Gravity.CENTER_VERTICAL);
        pet.setPadding(dp(24), 0, dp(24), 0);
        petOffBg = pressBg(FILL, PRESS, 36);
        GradientDrawable pon = new GradientDrawable();
        pon.setColor(0x3330D158);
        pon.setCornerRadius(dp(36));
        pon.setStroke(dp(2), OK);
        petOnBg = pon;
        pet.setBackground(petOffBg);
        petIconHold = new FrameLayout(this);
        pet.addView(petIconHold, new LinearLayout.LayoutParams(dp(32), dp(32)));
        petLabel = text(PetMode.buttonLabel(this), 22, TXT, medium);
        petLabel.setSingleLine(true);
        petLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams plb = new LinearLayout.LayoutParams(0, -2, 1f);
        plb.leftMargin = dp(12);
        pet.addView(petLabel, plb);
        pet.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            PetMode.toggle(getApplicationContext()); ui.postDelayed(musicRefresh, 800); } });
        pr(pet);
        petBtn = pet;
        FrameLayout.LayoutParams ppp = new FrameLayout.LayoutParams(dp(320), dp(72), Gravity.END | Gravity.CENTER_VERTICAL);
        ppp.rightMargin = dp(328);
        d.addView(pet, ppp);

        View line = new View(this);   // เส้นบางด้านบนของแถบ
        line.setBackgroundColor(HAIR);
        d.addView(line, new FrameLayout.LayoutParams(-1, 1, Gravity.TOP));
        return d;
    }

    private View mediaBtn(int kind, final int key) {
        return iconBtn(kind, TXT, 40, 0, new View.OnClickListener() { public void onClick(View v) { SwcWatch.media(key); } });
    }

    private View iconBtn(int kind, int color, int iconDp, int bg, View.OnClickListener l) {
        FrameLayout b = new FrameLayout(this);
        b.setBackground(pressBg(bg, bg == 0 ? FILL : PRESS, 24));
        b.addView(icon(kind, color), new FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER));
        b.setOnClickListener(l);
        pr(b);
        return b;
    }

    private View pill(int kind, String label, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(28), 0, dp(32), 0);
        b.setBackground(pressBg(FILL, PRESS, 36));
        b.addView(icon(kind, TXT), new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView t = text(label, 22, TXT, medium);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = dp(14);
        b.addView(t, tl);
        b.setOnClickListener(l);
        pr(b);
        return b;
    }

    /** ปุ่มโหมดสัตว์เลี้ยง: เปลี่ยนหน้าตาเฉพาะเมื่อสถานะเปลี่ยน (เปิด = เขียว OK) */
    private void showPet(boolean on) {
        if (petBtn == null || (petOn != null && petOn.booleanValue() == on)) return;
        petOn = on;
        int col = on ? OK : TXT;
        petBtn.setBackground(on ? petOnBg : petOffBg);
        petIconHold.removeAllViews();
        petIconHold.addView(PetMode.icon(this, col), new FrameLayout.LayoutParams(-1, -1));
        petLabel.setText(PetMode.buttonLabel(this));
        petLabel.setTextColor(col);
    }

    // ---------- แอร์ ----------
    private void nudge(final float d) {
        final Context app = getApplicationContext();
        Vhal.thread().post(new Runnable() { public void run() {
            Float cur = Vhal.getFloat(app, Vhal.HVAC_TEMP, Vhal.TEMP_AREAS);
            float base = targetTemp > 0 && System.currentTimeMillis() - tempSetAt < 3000 ? targetTemp : (cur != null && cur > 10 ? cur : -1);
            if (base < 0) return;   // อ่านอุณหภูมิไม่ได้ = ไม่สั่งมั่ว
            targetTemp = ClimateKeeper.clampTemp(base + d);
            tempSetAt = System.currentTimeMillis();
            Vhal.setFloat(app, Vhal.HVAC_TEMP, targetTemp, Vhal.TEMP_AREAS);
            final float shown = targetTemp;
            ui.post(new Runnable() { public void run() { cTemp.set(shown); } });
        } });
    }

    /** เปิด/ปิดแอร์ — Vhal.setAc อ่านสถานะก่อนเสมอ (คำสั่งของรถเป็นแบบสลับ) */
    private void toggleAc() {
        final Context app = getApplicationContext();
        Vhal.thread().post(new Runnable() { public void run() {
            Boolean cur = Vhal.getBool(app, Vhal.HVAC_AC_ON, Vhal.HVAC_AREAS);
            if (cur == null) { ui.post(new Runnable() { public void run() { toast("อ่านสถานะแอร์ไม่ได้"); } }); return; }
            boolean ok = Vhal.setAc(app, !cur);
            final Boolean now = ok ? Boolean.valueOf(!cur) : cur;
            ui.post(new Runnable() { public void run() { showAc(now); } });
        } });
    }

    private void showAc(Boolean on) {
        if (on == null ? acOn == null : on.equals(acOn)) return;   // ไม่เปลี่ยน = ไม่วาดใหม่
        acOn = on;
        boolean o = on != null && on;
        acBtn.setBackground(o ? acOnBg : acOffBg);
        acIcon.setColor(o ? ACC_TXT : (on == null ? TXT3 : TXT2));
    }

    // =====================================================================================
    // วนอ่านค่า (ทุก 1 วิ เฉพาะตอนหน้านี้อยู่บนจอ)
    // =====================================================================================
    private void poll() {
        if (!running) return;
        updateClock();
        final Context app = getApplicationContext();
        int nv = NavFeed.version();   // ไม่ binder · เปลี่ยนเมื่อสถานะนำทางเปลี่ยนเท่านั้น
        if (nv != navVer) { navVer = nv; applyNav(NavFeed.nav()); }
        showPet(PetMode.isOn(app));   // อ่าน field ใน ClimateKeeper ไม่ binder
        if (carPage == PAGE_CAR) VehicleStatus.refresh(app);   // ภายในกันถี่: ≥3 วิ/ครั้ง บน Vhal thread
        if (carPage == PAGE_TRIP && !tripLoading && System.currentTimeMillis() - tripAt >= 60000) loadTrip();
        Vhal.thread().post(new Runnable() { public void run() {
            final Double soc = TripLog.socPct(app);
            final Double rng = num(app, RANGE);
            final Double spd = num(app, TripLog.SPEED);
            final Integer gear = Vhal.getInt(app, TripLog.GEAR, TripLog.GLOBAL);
            final Float t = Vhal.getFloat(app, Vhal.HVAC_TEMP, Vhal.TEMP_AREAS);
            final Boolean ac = Vhal.getBool(app, Vhal.HVAC_AC_ON, Vhal.HVAC_AREAS);
            try { ChargePanel.feed(app, soc, gear); } catch (Throwable ex) { Log.w("EX2Home", "charge feed " + ex.getClass().getSimpleName()); }
            MediaFeed.Music mu0 = null;
            int mv0 = 0;
            try { mu0 = MediaFeed.music(app); mv0 = MediaFeed.version(); } catch (Throwable ex) { Log.w("EX2Home", "media " + ex.getClass().getSimpleName()); }   // อาจ binder (attach) → อยู่บน Vhal thread
            final MediaFeed.Music mu = mu0;
            final int mv = mv0;
            ui.post(new Runnable() { public void run() {
                if (isFinishing()) return;
                cSoc.set(soc == null ? null : Float.valueOf(Math.round(soc)));
                socBar.set(soc == null ? -1 : soc.floatValue());
                cRange.set(rng == null || rng <= 0 ? null : Float.valueOf(Math.round(rng)));
                cSpeed.set(spd == null ? null : Float.valueOf(Math.round(Math.abs(spd))));
                int g = -1;
                if (gear != null) for (int i = 0; i < 4; i++) if (gear == GEAR_VAL[i]) g = i;
                gearView.set(g);
                if (System.currentTimeMillis() - tempSetAt > 3000)
                    cTemp.set(t != null && t > 10 ? t : null);
                showAc(ac);

                // การ์ดรถ: ชาร์จเริ่ม = สลับเป็นหน้าชาร์จเอง · หยุดชาร์จ = กลับหน้ารถ (แตะสลับเองได้ระหว่างนั้น)
                boolean ch = ChargePanel.isCharging();
                if (ch != lastCharging) {
                    lastCharging = ch;
                    if (ch) setCarPage(PAGE_CHARGE, true);
                    else if (carPage == PAGE_CHARGE) setCarPage(PAGE_CAR, true);
                }
                if (carPage == PAGE_CHARGE) chargePanel.update();
                else if (carPage == PAGE_CAR) updateCarStatus();
                updatePulse();

                // การ์ดเพลง
                if (mu != null) { lastMusic = mu; musicVerNow = mv; }
                updateMusicVisibility();
                if (musicShown) refreshMusic();
            } });
        } });
        ui.removeCallbacks(tick);   // musicRefresh/ปุ่มอาจเรียก poll เสริม → กัน tick ซ้อนสาย
        ui.postDelayed(tick, 1000);
    }

    private void updateClock() {
        Calendar c = Calendar.getInstance();
        setIf(tvClock, new SimpleDateFormat("HH:mm", Locale.US).format(new Date(c.getTimeInMillis())));
        setIf(tvDate, "วัน" + DAYS[c.get(Calendar.DAY_OF_WEEK) - 1] + "ที่ " + c.get(Calendar.DAY_OF_MONTH) + " " + MONTHS[c.get(Calendar.MONTH)]);
    }

    private static Double num(Context c, int prop) {
        Float f = Vhal.getFloat(c, prop, TripLog.GLOBAL);
        if (f != null) return (double) f;
        Integer i = Vhal.getInt(c, prop, TripLog.GLOBAL);
        return i == null ? null : (double) i;
    }

    // =====================================================================================
    // helpers
    // =====================================================================================
    /** setText เฉพาะเมื่อข้อความเปลี่ยน → ไม่ relayout/redraw ทุกวินาที */
    private static void setIf(TextView v, String s) { if (v != null && !TextUtils.equals(v.getText(), s)) v.setText(s); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private TextView text(String t, int sp, int color, Typeface tf) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setTypeface(tf);
        v.setIncludeFontPadding(false);
        return v;
    }

    private View icon(int kind, int color) {
        View v = new View(this);
        v.setBackground(new Ic(kind, color));
        return v;
    }

    private GradientDrawable round(int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    /** พื้นปุ่มที่มี pressed state (เฟดออก 120ms ตอนปล่อย) — feedback ชัดทุกปุ่ม */
    private Drawable pressBg(int normal, int pressed, float rDp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, round(pressed, rDp));
        s.addState(new int[]{}, round(normal, rDp));
        s.setExitFadeDuration(120);
        return s;
    }

    // =====================================================================================
    // วิวที่วาดเอง
    // =====================================================================================

    /** กรอบหลัก: เว้นขอบล่างให้เนื้อหาจบที่ y=968 บนจอเสมอ (แถบระบบรถทับ 968–1080) ไม่ว่าหน้าต่างจะสูงเท่าไร */
    static final class SafeFrame extends FrameLayout {
        private final int[] loc = new int[2];
        boolean full;   // true = แถบระบบถูกซ่อนด้วย flag ของหน้านี้ → ไม่ต้องเว้นขอบล่าง
        SafeFrame(Context c) { super(c); }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            if (full) { if (getPaddingBottom() != 0) post(new Runnable() { public void run() { setPadding(0, 0, 0, 0); } }); return; }
            getLocationOnScreen(loc);
            DisplayMetrics dm = new DisplayMetrics();
            try { ((WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm); }
            catch (Throwable e) { return; }
            int limit = Math.round(dm.heightPixels * (float) SAFE_H / SCREEN_H);
            final int pad = Math.max(0, loc[1] + (b - t) - limit);
            if (pad != getPaddingBottom()) post(new Runnable() { public void run() { setPadding(0, 0, 0, pad); } });
        }
    }

    /** ปกอัลบั้มมุมมน (center-crop) · ไม่มีปก = ไอคอนโน้ตบนพื้นเทา · ปกเปลี่ยน = crossfade ~300ms (ValueAnimator จบแล้วหยุด) · วาดใหม่เฉพาะตอนปกเปลี่ยน */
    static final class ArtView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Matrix m = new Matrix();
        private final Ic note = new Ic(Ic.MUSIC, TXT3);
        private Bitmap bm, prevBm;
        private BitmapShader sh, prevSh;
        private float fade = 1f;   // 0..1 ความทึบของปกใหม่ที่ซ้อนทับปกเก่า
        private ValueAnimator anim;
        private int gen;
        ArtView(Context c) { super(c); }
        void setArt(Bitmap b) {
            if (b == bm) return;
            Bitmap oldBm = bm;
            BitmapShader oldSh = sh;
            bm = b;
            sh = b == null ? null : new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            gen++;
            if (anim != null) { ValueAnimator o = anim; anim = null; o.cancel(); }
            if (!HomeAnim.enabled(getContext()) || !isShown()) { prevBm = null; prevSh = null; fade = 1f; invalidate(); return; }
            prevBm = oldBm; prevSh = oldSh;
            fade = 0f;
            final int g = gen;
            anim = HomeAnim.tween(HomeAnim.ART_DUR, HomeAnim.ease(), new HomeAnim.Frame() { public void at(float t) {
                if (g != gen) return;
                fade = t;
                invalidate();
            } }, new Runnable() { public void run() {
                if (g != gen) return;
                prevBm = null; prevSh = null; fade = 1f; anim = null;
                invalidate();
            } });
            anim.start();
            invalidate();
        }
        /** จบ crossfade ทันที (onPause) */
        void finish() { if (anim != null) { ValueAnimator o = anim; o.cancel(); } }
        private void layer(Canvas c, Bitmap b, BitmapShader s, int alpha, float w, float h, float rad) {
            if (alpha <= 0) return;
            if (s != null && b != null) {
                float sc = Math.max(w / b.getWidth(), h / b.getHeight());
                m.setScale(sc, sc);
                m.postTranslate((w - b.getWidth() * sc) / 2f, (h - b.getHeight() * sc) / 2f);
                s.setLocalMatrix(m);
                p.setShader(s);
                p.setAlpha(alpha);
                c.drawRoundRect(r, rad, rad, p);
                p.setShader(null);
                p.setAlpha(255);
            } else {
                p.setColor(FILL);
                p.setAlpha(alpha);
                c.drawRoundRect(r, rad, rad, p);
                p.setAlpha(255);
                note.setBounds((int) (w * 0.3f), (int) (h * 0.3f), (int) (w * 0.7f), (int) (h * 0.7f));
                note.setAlpha(alpha);
                note.draw(c);
                note.setAlpha(255);
            }
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), rad = 24 * getResources().getDisplayMetrics().density;
            r.set(0, 0, w, h);
            if (fade < 1f) layer(c, prevBm, prevSh, 255, w, h, rad);   // ปกเก่าเต็ม แล้วปกใหม่ค่อย ๆ ทับ
            layer(c, bm, sh, Math.round(255 * fade), w, h, rad);
        }
    }

    /** แถบเวลาเพลง: แตะ/ลากเพื่อ seek · วาดใหม่เมื่อปลายแถบขยับ ≥ 1px (จึงเคลื่อนเนียนแต่ไม่วาดถี่เกิน) · ไม่วาดระหว่างลากทับค่าจาก poll */
    static final class SeekView extends View {
        interface OnSeek { void onSeek(long ms); }
        OnSeek listener;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private long pos, dur;
        private int px = -1;
        private boolean drag;
        private float dragF;
        SeekView(Context c) { super(c); }
        boolean dragging() { return drag; }
        void set(long pos, long dur) {
            if (drag) return;
            float pad = 16 * getResources().getDisplayMetrics().density;
            int npx = HomeAnim.barPx(pos, dur, Math.max(1, Math.round(getWidth() - 2 * pad)));
            if (npx == px && dur == this.dur) { this.pos = pos; return; }   // ขยับไม่ถึง 1px = ไม่วาด
            px = npx;
            this.pos = pos; this.dur = dur;
            invalidate();
        }
        private float frac(float x) {
            float d = getResources().getDisplayMetrics().density, pad = 16 * d;
            float f = (x - pad) / Math.max(1f, getWidth() - 2 * pad);
            return f < 0 ? 0 : f > 1 ? 1 : f;
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (dur <= 0) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    drag = true; dragF = frac(e.getX()); invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (drag) { dragF = frac(e.getX()); invalidate(); }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (drag) {
                        drag = false;
                        long ms = (long) (dragF * dur);
                        pos = ms; px = -1;
                        invalidate();
                        if (listener != null) listener.onSeek(ms);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    drag = false; px = -1; invalidate();
                    return true;
            }
            return super.onTouchEvent(e);
        }
        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density, pad = 16 * d, bh = 10 * d;
            float w = getWidth(), cy = getHeight() / 2f, x0 = pad, x1 = w - pad;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF26282D);
            r.set(x0, cy - bh / 2, x1, cy + bh / 2);
            c.drawRoundRect(r, bh / 2, bh / 2, p);
            float f = drag ? dragF : (dur > 0 ? Math.min(1f, (float) pos / dur) : 0f);
            float px = x0 + (x1 - x0) * f;
            if (f > 0) {
                p.setColor(ACC);
                r.set(x0, cy - bh / 2, Math.max(x0 + bh, px), cy + bh / 2);
                c.drawRoundRect(r, bh / 2, bh / 2, p);
            }
            if (dur > 0) {
                p.setColor(TXT);
                c.drawCircle(px, cy, (drag ? 14 : 9) * d, p);
            }
        }
    }

    /** ตัวเลือกเกียร์ P R N D — ไฮไลต์เลื่อนระหว่างตัวอักษร ~220ms (ValueAnimator จบแล้วหยุด) · วาดใหม่เฉพาะเมื่อเกียร์เปลี่ยน */
    static final class GearView extends View {
        private static final String[] N = {"P", "R", "N", "D"};
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Typeface tf;
        private int sel = -2;
        private float hx, ha;   // ตำแหน่งไฮไลต์ (หน่วย = ช่องตัวอักษร) + ความทึบ (0 = ไม่มีเกียร์)
        private ValueAnimator anim;
        private int gen;
        GearView(Context c, Typeface tf) { super(c); this.tf = tf; }
        void set(int g) {
            if (g == sel) return;
            boolean first = sel == -2;
            sel = g;
            final float fa = ha, ta = g >= 0 ? 1f : 0f, tx = g >= 0 ? g : hx;
            final float fx = (g >= 0 && fa <= 0.01f) ? tx : hx;   // เพิ่งมีเกียร์หลังไม่มี → ไม่ต้องไถ แค่ค่อยโผล่
            gen++;
            if (anim != null) { ValueAnimator o = anim; anim = null; o.cancel(); }
            if (first || !HomeAnim.enabled(getContext()) || !isShown()) { hx = tx; ha = ta; invalidate(); return; }
            final int gg = gen;
            anim = HomeAnim.tween(HomeAnim.GEAR_DUR, HomeAnim.ease(), new HomeAnim.Frame() { public void at(float t) {
                if (gg != gen) return;
                hx = HomeAnim.lerp(fx, tx, t); ha = HomeAnim.lerp(fa, ta, t);
                invalidate();
            } }, new Runnable() { public void run() { if (gg == gen) anim = null; } });
            anim.start();
        }
        /** จบทันทีที่เกียร์ปลายทาง (onPause) */
        void finish() { if (anim != null) anim.cancel(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
            float pad = 6 * d, cw = (w - 2 * pad) / 4f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(FILL);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            if (ha > 0.01f) {
                float x = pad + cw * hx;
                p.setColor(0xFF3A3C42);
                p.setAlpha(Math.round(255 * Math.min(1f, ha)));
                r.set(x, pad, x + cw, h - pad);
                c.drawRoundRect(r, (h - 2 * pad) / 2, (h - 2 * pad) / 2, p);
                p.setAlpha(255);
            }
            p.setTypeface(tf);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(30 * getResources().getDisplayMetrics().scaledDensity);
            Paint.FontMetrics fm = p.getFontMetrics();
            for (int i = 0; i < 4; i++) {
                float x = pad + cw * i;
                p.setColor(HomeAnim.lerpColor(TXT3, TXT, HomeAnim.gearCloseness(hx, i, ha)));
                c.drawText(N[i], x + cw / 2, h / 2 - (fm.ascent + fm.descent) / 2, p);
            }
        }
    }

    /** แถบแบต — สีตามระดับ (เขียว / เหลือง < 35% / แดง < 20%) · ความกว้างและสี tween ~350ms เมื่อค่าเปลี่ยน (วาดเศษส่วนใน onDraw ไม่ relayout) */
    static final class SocBar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float v = -2;        // ค่าเป้าหมาย
        private float shown = -2;    // ค่าที่วาดอยู่ (ระหว่าง tween)
        private int col = OK;
        private ValueAnimator anim;
        private int gen;
        SocBar(Context c) { super(c); }
        private static int colorFor(float s) { return HomeAnim.socColor(s, BAD, WARN, OK); }
        void set(float soc) {
            if (soc == v) return;
            final float from = shown, to = soc;
            final int fromCol = col, toCol = soc < 0 ? col : colorFor(soc);
            v = soc;
            gen++;
            if (anim != null) { ValueAnimator o = anim; anim = null; o.cancel(); }
            if (soc < 0 || from < 0 || !HomeAnim.enabled(getContext()) || !isShown() || !HomeAnim.shouldTween(from, to, 0.05f)) {
                shown = soc; col = toCol; invalidate(); return;
            }
            final int g = gen;
            anim = HomeAnim.tween(HomeAnim.BAR_DUR, HomeAnim.ease(), new HomeAnim.Frame() { public void at(float t) {
                if (g != gen) return;
                shown = HomeAnim.lerp(from, to, t);
                col = HomeAnim.lerpColor(fromCol, toCol, t);   // เขียว/เหลือง/แดง crossfade
                invalidate();
            } }, new Runnable() { public void run() { if (g == gen) anim = null; } });
            anim.start();
        }
        /** จบ tween ทันทีที่ค่าปลายทาง (onPause) */
        void finish() { if (anim != null) anim.cancel(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setColor(0xFF26282D);
            r.set(0, 0, w, h);
            c.drawRoundRect(r, h / 2, h / 2, p);
            if (shown < 0) return;
            p.setColor(col);
            r.set(0, 0, Math.max(h, w * Math.min(100f, shown) / 100f), h);
            c.drawRoundRect(r, h / 2, h / 2, p);
        }
    }

    /** ภาพรถ EX2 จริงเป็นพื้นการ์ด: ความกว้างเต็มการ์ด จัดกลางแนวตั้ง · มุมโค้งตามการ์ด · ไล่เฉดบน/ล่างเข้าสีการ์ด #101113 ให้ตัวเลขอ่านชัด */
    static final class CarImage extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), g = new Paint();
        private final RectF r = new RectF();
        private final Matrix m = new Matrix();
        private Bitmap bm;
        private BitmapShader sh;
        CarImage(Context c) { super(c); }
        void setBitmap(Bitmap b) { bm = b; sh = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            if (bm == null) return;
            float w = getWidth(), h = getHeight(), rad = 28 * getResources().getDisplayMetrics().density;
            float s = w / bm.getWidth();
            m.setScale(s, s);
            m.postTranslate(0, (h - bm.getHeight() * s) / 2f);
            sh.setLocalMatrix(m);
            r.set(0, 0, w, h);
            p.setShader(sh);
            c.drawRoundRect(r, rad, rad, p);
            // ไล่เฉดบน/ล่างเป็นสีการ์ด (ส่วนที่ภาพไม่ถึงเวลาการ์ดสูงกว่าภาพ ก็กลืนกัน)
            g.setShader(new LinearGradient(0, 0, 0, h * 0.30f, 0xFF101113, 0x00101113, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, rad, rad, g);
            g.setShader(new LinearGradient(0, h, 0, h * 0.68f, 0xFF101113, 0x00101113, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, rad, rad, g);
        }
    }

    /**
     * ภาพรถมุมบน (หัวไปทางขวา) — ตัวถังเงินเมทัลลิก ไล่เฉด · หลังคากระจกดำ · ไฟหน้าแถบขาว · ไฟท้ายแดง · แสงพื้นจาง ๆ
     * วาดครั้งเดียว (ไม่มีค่าที่เปลี่ยน → hardware display list ถูกใช้ซ้ำ ไม่วาดใหม่ทุกวินาที)
     * พิกัดออกแบบ: รถหัวขึ้น x∈[-50,50] y∈[-111,111] แล้วหมุน 90° ให้หัวชี้ขวา
     */
    static final class CarView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path body = new Path(), glass = new Path(), tmp = new Path();
        private Shader bodySh, glassSh, glowSh;
        private float k, cx, cy;
        CarView(Context c) {
            super(c);
            body.moveTo(0, -110);
            body.cubicTo(28, -110, 43, -107, 45.5f, -94);
            body.cubicTo(47.5f, -84, 48, -70, 48.5f, -56);
            body.cubicTo(50, -20, 50, 40, 49, 66);
            body.cubicTo(48.5f, 84, 47.5f, 96, 45, 103);
            body.cubicTo(42, 109, 28, 111, 0, 111);
            body.cubicTo(-28, 111, -42, 109, -45, 103);
            body.cubicTo(-47.5f, 96, -48.5f, 84, -49, 66);
            body.cubicTo(-50, 40, -50, -20, -48.5f, -56);
            body.cubicTo(-48, -70, -47.5f, -84, -45.5f, -94);
            body.cubicTo(-43, -107, -28, -110, 0, -110);
            body.close();
            glass.moveTo(-36, -50);
            glass.cubicTo(-28, -60, 28, -60, 36, -50);
            glass.lineTo(38.5f, -28);
            glass.cubicTo(40.5f, 0, 40.5f, 40, 37.5f, 64);
            glass.lineTo(34, 76);
            glass.cubicTo(20, 81, -20, 81, -34, 76);
            glass.lineTo(-37.5f, 64);
            glass.cubicTo(-40.5f, 40, -40.5f, 0, -38.5f, -28);
            glass.close();
            bodySh = new LinearGradient(-50, 0, 50, 0, new int[]{0xFF34373E, 0xFF80858F, 0xFFA9AEB7, 0xFF80858F, 0xFF34373E},
                    new float[]{0f, 0.26f, 0.5f, 0.74f, 1f}, Shader.TileMode.CLAMP);
            glassSh = new LinearGradient(0, -60, 0, 81, new int[]{0xFF1E2736, 0xFF0B0E13, 0xFF0B0E13, 0xFF1A202B},
                    new float[]{0f, 0.3f, 0.78f, 1f}, Shader.TileMode.CLAMP);
            glowSh = new RadialGradient(0, 0, 1f, new int[]{0xFF1F232B, 0x001F232B}, null, Shader.TileMode.CLAMP);
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            k = Math.min(w * 0.86f / 224f, h * 0.78f / 118f);   // ยาว 224 (รวมกระจกข้าง) · กว้าง 118
            cx = w / 2f; cy = h / 2f;
        }
        @Override protected void onDraw(Canvas c) {
            if (k <= 0) return;
            // แสงพื้นใต้รถ (วงรีจาง)
            c.save();
            c.translate(cx, cy);
            c.scale(k * 150, k * 78);
            p.setStyle(Paint.Style.FILL);
            p.setShader(glowSh);
            c.drawCircle(0, 0, 1f, p);
            p.setShader(null);
            c.restore();

            c.save();
            c.translate(cx, cy);
            c.rotate(90);
            c.scale(k, k);
            // ล้อ (โผล่จากตัวถังเล็กน้อย)
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF070708);
            for (float wy : new float[]{-80, 50}) {
                c.drawRoundRect(-54, wy, -42, wy + 34, 5, 5, p);
                c.drawRoundRect(42, wy, 54, wy + 34, 5, 5, p);
            }
            // กระจกมองข้าง
            p.setColor(0xFF6E737C);
            c.drawOval(-57, -51, -47, -43, p);
            c.drawOval(47, -51, 57, -43, p);
            // ตัวถัง
            p.setShader(bodySh);
            c.drawPath(body, p);
            p.setShader(null);
            // เส้นสันฝากระโปรง
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(1.2f);
            p.setColor(0x33FFFFFF);
            c.drawLine(-17, -104, -23, -60, p);
            c.drawLine(17, -104, 23, -60, p);
            // หลังคากระจก
            p.setStyle(Paint.Style.FILL);
            p.setShader(glassSh);
            c.drawPath(glass, p);
            p.setShader(null);
            p.setColor(0xFF050608);   // เสากลาง
            c.drawRect(-40, 10, 40, 13, p);
            tmp.reset();   // แสงสะท้อนกระจกหน้า
            tmp.moveTo(-22, -54); tmp.lineTo(-8, -56.5f); tmp.lineTo(-22, -33); tmp.lineTo(-33, -31); tmp.close();
            p.setColor(0x14FFFFFF);
            c.drawPath(tmp, p);
            // ขอบตัวถัง
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.2f);
            p.setColor(0x40FFFFFF);
            c.drawPath(body, p);
            // ไฟหน้า (แถบเดียวยาว) + แสงฟุ้ง
            tmp.reset();
            tmp.moveTo(-38, -100); tmp.quadTo(0, -109, 38, -100);
            p.setStrokeWidth(7f);
            p.setColor(0x26EAF2FF);
            c.drawPath(tmp, p);
            p.setStrokeWidth(2.6f);
            p.setColor(0xF2EAF2FF);
            c.drawPath(tmp, p);
            // ไฟท้าย
            tmp.reset();
            tmp.moveTo(-40, 104); tmp.quadTo(0, 111, 40, 104);
            p.setStrokeWidth(7f);
            p.setColor(0x33FF3B30);
            c.drawPath(tmp, p);
            p.setStrokeWidth(2.6f);
            p.setColor(0xE6FF3B30);
            c.drawPath(tmp, p);
            c.restore();
        }
    }

    /** ลายถนนจาง ๆ มุมขวาบนของการ์ดนำทาง (ตกแต่ง ไม่ใช่แผนที่จริง) — วาดครั้งเดียว */
    static final class RouteArt extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path road = new Path();
        private final DashPathEffect dash;
        RouteArt(Context c) {
            super(c);
            float d = c.getResources().getDisplayMetrics().density;
            dash = new DashPathEffect(new float[]{10 * d, 12 * d}, 0);
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            road.reset();
            road.moveTo(w * 0.50f, h * 0.40f);
            road.cubicTo(w * 0.62f, h * 0.40f, w * 0.63f, h * 0.13f, w * 0.75f, h * 0.14f);
            road.cubicTo(w * 0.86f, h * 0.15f, w * 0.84f, h * 0.33f, w * 0.93f, h * 0.30f);
        }
        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            int w = getWidth(), h = getHeight();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setPathEffect(null);
            p.setStrokeWidth(16 * d);
            p.setColor(0xFF1A1C21);
            c.drawPath(road, p);
            p.setStrokeWidth(2 * d);
            p.setColor(0xFF2E3138);
            p.setPathEffect(dash);
            c.drawPath(road, p);
            p.setPathEffect(null);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x803E6AE1);   // จุดเริ่ม
            c.drawCircle(w * 0.50f, h * 0.40f, 10 * d, p);
            p.setColor(0xFFF5F5F7);
            c.drawCircle(w * 0.50f, h * 0.40f, 4 * d, p);
            p.setColor(0xFF2A2D34);   // ปลายทาง
            c.drawCircle(w * 0.93f, h * 0.30f, 14 * d, p);
            p.setColor(ACC);
            c.drawCircle(w * 0.93f, h * 0.30f, 5 * d, p);
        }
    }

    /** ไอคอนเส้น (แนว Lucide: เส้น 2/24 ปลายมน) วาดด้วย Path ล้วน ไม่พึ่งฟอนต์/hidden API */
    static final class Ic extends Drawable {
        static final int SNOW = 0, MINUS = 1, PLUS = 2, PREV = 3, PLAYPAUSE = 4, NEXT = 5, GRID = 6, SEARCH = 7,
                HOME = 8, WORK = 9, BOLT = 10, CLOSE = 11, GEAR = 12, NAV = 13, SPLIT = 14, MUSIC = 15, PLAY = 16, PAUSE = 17;
        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path t = new Path();
        Ic(int kind, int color) {
            this.kind = kind;
            p.setColor(color);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }
        void setColor(int c) { if (p.getColor() != c) { p.setColor(c); invalidateSelf(); } }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height()) / 24f;
            c.save();
            c.translate(b.left + (b.width() - 24 * s) / 2f, b.top + (b.height() - 24 * s) / 2f);
            c.scale(s, s);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            t.reset();
            switch (kind) {
                case SNOW:
                    c.drawLine(2, 12, 22, 12, p); c.drawLine(12, 2, 12, 22, p);
                    poly(c, 20, 16, 16, 12, 20, 8); poly(c, 4, 8, 8, 12, 4, 16);
                    poly(c, 16, 4, 12, 8, 8, 4); poly(c, 8, 20, 12, 16, 16, 20);
                    break;
                case MINUS: c.drawLine(5, 12, 19, 12, p); break;
                case PLUS: c.drawLine(5, 12, 19, 12, p); c.drawLine(12, 5, 12, 19, p); break;
                case PREV:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(19, 5); t.lineTo(8.5f, 12); t.lineTo(19, 19); t.close(); c.drawPath(t, p);
                    c.drawRoundRect(5, 5, 7.6f, 19, 1, 1, p);
                    break;
                case NEXT:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(5, 5); t.lineTo(15.5f, 12); t.lineTo(5, 19); t.close(); c.drawPath(t, p);
                    c.drawRoundRect(16.4f, 5, 19, 19, 1, 1, p);
                    break;
                case PLAYPAUSE:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(2, 5); t.lineTo(12.5f, 12); t.lineTo(2, 19); t.close(); c.drawPath(t, p);
                    c.drawRoundRect(15, 5, 17.6f, 19, 1, 1, p);
                    c.drawRoundRect(19.4f, 5, 22, 19, 1, 1, p);
                    break;
                case GRID:
                    c.drawRoundRect(3, 3, 10, 10, 1.5f, 1.5f, p); c.drawRoundRect(14, 3, 21, 10, 1.5f, 1.5f, p);
                    c.drawRoundRect(3, 14, 10, 21, 1.5f, 1.5f, p); c.drawRoundRect(14, 14, 21, 21, 1.5f, 1.5f, p);
                    break;
                case SEARCH: c.drawCircle(11, 11, 7, p); c.drawLine(16.2f, 16.2f, 21, 21, p); break;
                case HOME:
                    poly(c, 3, 10.5f, 12, 3.5f, 21, 10.5f);
                    poly(c, 5, 9, 5, 20.5f, 19, 20.5f, 19, 9);
                    poly(c, 10, 20.5f, 10, 14.5f, 14, 14.5f, 14, 20.5f);
                    break;
                case WORK:
                    c.drawRoundRect(2.5f, 7, 21.5f, 20.5f, 2, 2, p);
                    poly(c, 9, 7, 9, 4.5f, 15, 4.5f, 15, 7);
                    c.drawLine(2.5f, 13, 21.5f, 13, p);
                    break;
                case BOLT:
                    t.moveTo(13, 2); t.lineTo(4, 14); t.lineTo(12, 14); t.lineTo(11, 22); t.lineTo(20, 10); t.lineTo(12, 10); t.close();
                    c.drawPath(t, p);
                    break;
                case CLOSE: c.drawLine(6, 6, 18, 18, p); c.drawLine(18, 6, 6, 18, p); break;
                case GEAR:
                    c.drawCircle(12, 12, 3, p);
                    c.drawCircle(12, 12, 7, p);
                    for (int i = 0; i < 8; i++) {
                        double a = Math.PI / 4 * i;
                        c.drawLine(12 + 7 * (float) Math.cos(a), 12 + 7 * (float) Math.sin(a), 12 + 10 * (float) Math.cos(a), 12 + 10 * (float) Math.sin(a), p);
                    }
                    break;
                case NAV:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(3, 11); t.lineTo(22, 2); t.lineTo(13, 21); t.lineTo(11, 13); t.close();
                    c.drawPath(t, p);
                    break;
                case SPLIT:
                    c.drawRoundRect(3, 4, 21, 20, 2, 2, p);
                    c.drawLine(12, 4, 12, 20, p);
                    break;
                case MUSIC:
                    c.drawLine(12, 17, 12, 4, p);
                    c.drawLine(12, 4, 19, 6.5f, p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(8.5f, 17.5f, 3.5f, p);
                    break;
                case PLAY:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(6.5f, 3.5f); t.lineTo(20, 12); t.lineTo(6.5f, 20.5f); t.close(); c.drawPath(t, p);
                    break;
                case PAUSE:
                    p.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(5.5f, 4, 10, 20, 1.2f, 1.2f, p);
                    c.drawRoundRect(14, 4, 18.5f, 20, 1.2f, 1.2f, p);
                    break;
            }
            c.restore();
        }
        private void poly(Canvas c, float... xy) {
            t.reset();
            t.moveTo(xy[0], xy[1]);
            for (int i = 2; i < xy.length; i += 2) t.lineTo(xy[i], xy[i + 1]);
            c.drawPath(t, p);
            t.reset();
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
