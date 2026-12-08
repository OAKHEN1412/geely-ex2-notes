package com.oakhen.nav;

import android.os.Bundle;

/**
 * The map/guidance engine behind the shared UI. osm = MapLibre + OSRM + own engine,
 * google = Navigation SDK. The shared chrome (search, recents, intents, buttons) lives in MainActivity.
 */
public interface NavBackend {
    /** Called once from onCreate after the chrome is ready. */
    void begin(Bundle savedState);

    /** Start guidance to p (may be called before the backend is ready; it must queue it). */
    void navigateTo(Place p);

    void stopNavigation();

    void setMuted(boolean muted);

    void setSimulate(boolean on);

    /** Debug builds: start point for a simulated drive. */
    void setDebugOrigin(double lat, double lng);

    void recenter();

    void showOverview();

    /** Debug builds: orbit three fake cars around the ego. */
    void setFakeCars(boolean on);

    /** true when the backend draws its own header/footer (google); false = MainActivity shows the banner/bottom bar. */
    boolean ownsGuidanceUi();

    void onStart();
    void onResume();
    void onPause();
    void onStop();
    void onLowMemory();
    void onSaveInstanceState(Bundle out);
    void onDestroy();
}
