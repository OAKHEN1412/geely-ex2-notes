package com.oakhen.nav;

import android.os.Handler;
import android.os.Looper;

import java.util.List;

/**
 * Feeds a {@link VehicleOverlay} around the last ego pose from (a) the real {@link LiveObjectFeed}
 * (all builds; has priority) and (b) the debug-only {@link FakeVehicleSource} at 5 Hz.
 */
public final class OverlayDriver {
    private final VehicleOverlay overlay;
    private final FakeVehicleSource source = new FakeVehicleSource();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean running, hasEgo;
    private double lat, lng, bearing;
    /** Receives every live frame (full data) on the main thread; used by the park view. */
    public interface FrameListener {
        void onLiveFrame(LiveObjectFeed.Frame frame);
        void onLiveTimeout();
    }

    private static volatile FrameListener frameListener;

    public static void setFrameListener(FrameListener l) { frameListener = l; }

    private final LiveObjectFeed live = new LiveObjectFeed(new LiveObjectFeed.Sink() {
        @Override public void onFrameData(LiveObjectFeed.Frame f) {
            FrameListener l = frameListener;
            if (l != null) l.onLiveFrame(f);
        }
        @Override public void onFrame(List<NearbyObject> objects) {
            if (hasEgo) overlay.update(objects, lat, lng, bearing);
        }
        @Override public void onTimeout() {
            overlay.clear();
            FrameListener l = frameListener;
            if (l != null) l.onLiveTimeout();
        }
    });

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (hasEgo && !live.isLive()) overlay.update(source.at(System.currentTimeMillis()), lat, lng, bearing);
            handler.postDelayed(this, 200);
        }
    };

    public OverlayDriver(VehicleOverlay overlay) {
        this.overlay = overlay;
    }

    public void setEgo(double lat, double lng, double bearing) {
        this.lat = lat;
        this.lng = lng;
        this.bearing = bearing;
        hasEgo = true;
    }

    public void setEnabled(boolean on) {
        if (on == running) return;
        running = on;
        if (on) handler.post(tick); else { handler.removeCallbacks(tick); if (!live.isLive()) overlay.clear(); }
    }

    public boolean isEnabled() {
        return running;
    }

    /** Start/stop the live TCP feed (call from onStart/onStop). */
    public void startLive() { live.start(); }

    public void stopLive() { live.stop(); }

    /** true while live frames are arriving. */
    public boolean isLive() { return live.isLive(); }

    public void stop() {
        running = false;
        handler.removeCallbacks(tick);
        live.stop();
    }
}
