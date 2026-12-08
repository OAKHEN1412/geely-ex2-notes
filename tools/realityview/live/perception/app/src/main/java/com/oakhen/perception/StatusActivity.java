package com.oakhen.perception;

import android.app.Activity;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Launcher entry: makes sure the service runs and shows its live status + annotated image (refresh 1 s). */
public class StatusActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView tv;
    private ImageView iv;
    private long seq = -1;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        startForegroundService(new Intent(this, PerceptionService.class));
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        tv = new TextView(this);
        tv.setTextSize(14);
        tv.setTextIsSelectable(true);
        l.addView(iv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        l.addView(tv);
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        setContentView(sv);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            Pipeline p = PerceptionService.sPipe;
            if (p == null) tv.setText("service starting...");
            else {
                p.wantPreview(3000);
                String s = p.statusJson();
                try { s = new org.json.JSONObject(s).toString(2); } catch (Throwable ignored) {}
                tv.setText(s);
                long q = p.jpegSeq();
                if (q != seq) {
                    byte[] j = p.waitJpeg(q - 1, 0);
                    if (j != null) iv.setImageBitmap(BitmapFactory.decodeByteArray(j, 0, j.length));
                    seq = q;
                }
            }
            h.postDelayed(this, 1000);
        }
    };

    @Override protected void onResume() { super.onResume(); h.post(tick); }
    @Override protected void onPause() { h.removeCallbacks(tick); super.onPause(); }
}
