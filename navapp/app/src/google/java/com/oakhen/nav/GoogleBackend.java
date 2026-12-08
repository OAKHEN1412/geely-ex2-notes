package com.oakhen.nav;

import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.libraries.navigation.AudioGuidanceSettings;
import com.google.android.libraries.navigation.DisplayOptions;
import com.google.android.libraries.navigation.NavigationApi;
import com.google.android.libraries.navigation.NavigationFragment;
import com.google.android.libraries.navigation.Navigator;
import com.google.android.libraries.navigation.RoadSnappedLocationProvider;
import com.google.android.libraries.navigation.RoutingOptions;
import com.google.android.libraries.navigation.SimulationOptions;
import com.google.android.libraries.navigation.Waypoint;

/**
 * google flavor: Google Navigation SDK. The SDK draws its own header (turn card), footer (ETA card),
 * speedometer + speed limit; voice guidance follows the device locale. MainActivity supplies search,
 * recents, intents and the stop / mute / recenter / overview buttons.
 */
final class GoogleBackend implements NavBackend {
    private static final String TAG = "OakhenNav";

    private final MainActivity act;
    private final GoogleVehicleOverlay overlay = new GoogleVehicleOverlay();
    private final OverlayDriver cars = new OverlayDriver(overlay);

    private NavigationFragment navFragment;
    private GoogleMap googleMap;
    private Navigator navigator;
    private boolean starting;          // a start-up pass (terms / permission / navigator) is in flight
    private Place destination;
    private Place pendingPlace;
    private boolean muted, simulate;
    private double[] debugOrigin;

    GoogleBackend(MainActivity act) {
        this.act = act;
    }

    @Override public boolean ownsGuidanceUi() { return true; }
    @Override public void onStart() { cars.startLive(); }
    @Override public void onResume() { }
    @Override public void onPause() { }
    @Override public void onStop() { cars.stopLive(); }
    @Override public void onLowMemory() { }
    @Override public void onSaveInstanceState(Bundle out) { }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        cars.stop();
        try {
            if (roadListener != null) NavigationApi.getRoadSnappedLocationProvider(act.getApplication()).removeLocationListener(roadListener);
        } catch (RuntimeException ignored) { }
        if (navigator != null && act.isFinishing()) {
            try {
                if (simulate) navigator.getSimulator().unsetUserLocation();
                navigator.stopGuidance();
                navigator.clearDestinations();
                navigator.cleanup();
            } catch (RuntimeException e) {
                Log.w(TAG, "cleanup failed", e);
            }
        }
    }

    @Override public void setMuted(boolean m) { muted = m; applyAudio(); }
    @Override public void setDebugOrigin(double lat, double lng) { debugOrigin = new double[]{lat, lng}; }
    @Override public void setFakeCars(boolean on) { cars.setEnabled(on); }

    @Override
    public void setSimulate(boolean on) {
        simulate = on;
        if (navigator != null && act.isNavigating()) {
            if (on) startSimulation(); else navigator.getSimulator().unsetUserLocation();
        }
    }

    // =====================================================================================
    // start-up: terms -> key -> permission -> map -> navigator
    // =====================================================================================
    @Override
    public void begin(@Nullable Bundle saved) {
        startup();
    }

    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable watchdog = this::watchdogFired;

    private void watchdogFired() {
        if (navigator == null) {
            starting = false;
            Log.w(TAG, "Navigator not ready after 20 s (map ready=" + (googleMap != null) + ")");
            act.showBanner(act.getString(R.string.err_nav_timeout), act.getString(R.string.retry), this::startup);
        }
    }

    private void startup() {
        if (navigator != null || starting) return;
        starting = true;
        act.hideBanner();
        if (BuildConfig.DEBUG && act.getIntent().hasExtra("reset_terms")) {
            NavigationApi.resetTermsAccepted(act.getApplication());
            act.getIntent().removeExtra("reset_terms");
        }

        Log.i(TAG, "startup: termsAccepted=" + NavigationApi.areTermsAccepted(act.getApplication()));
        // 1. Terms first. (If Google never shows the dialog, e.g. key rejected, the watchdog explains.)
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, 20_000);
        if (!NavigationApi.areTermsAccepted(act.getApplication())) {
            try {
                NavigationApi.showTermsAndConditionsDialog(act, act.getString(R.string.terms_company), act.getString(R.string.terms_title), accepted -> {
                    starting = false;
                    main.removeCallbacks(watchdog);
                    if (accepted) startup();
                    else act.showBanner(act.getString(R.string.err_terms), act.getString(R.string.err_terms_btn), this::startup);
                });
            } catch (RuntimeException e) {
                starting = false;
                Log.e(TAG, "terms dialog failed", e);
                act.showBanner(act.getString(R.string.err_init_exception, e.getMessage()), act.getString(R.string.retry), this::startup);
            }
            return;
        }

        // 2. Key present?
        if (!BuildConfig.HAS_MAPS_KEY) {
            starting = false;
            act.showBanner(act.getString(R.string.err_no_key), null, null);
            return;
        }

        // 3. Location permission, then map + navigator.
        Log.i(TAG, "startup: key present, ensuring location permission");
        act.ensureLocation(() -> {
            main.removeCallbacks(watchdog);
            main.postDelayed(watchdog, 20_000);
            try {
                initMapAndNavigator();
            } catch (RuntimeException e) {
                starting = false;
                Log.e(TAG, "map/navigator init failed", e);
                act.showBanner(act.getString(R.string.err_init_exception, e.getMessage()), act.getString(R.string.retry), this::startup);
            }
        });
    }

    private void initMapAndNavigator() {
        if (navFragment == null) {
            navFragment = NavigationFragment.newInstance();
            act.getSupportFragmentManager().beginTransaction().replace(R.id.map_container, navFragment).commitNow();
        }
        navFragment.getMapAsync(map -> {
            Log.i(TAG, "GoogleMap ready");
            googleMap = map;
            overlay.attach(map);
            map.setBuildingsEnabled(true);
            map.setTrafficEnabled(true);
            map.setMyLocationEnabled(true);
            map.followMyLocation(GoogleMap.CameraPerspective.TILTED);
            // The SDK's own guidance UI: header, footer, speedometer + speed limit. Night mode is automatic.
            navFragment.setHeaderEnabled(true);
            navFragment.setEtaCardEnabled(true);
            navFragment.setSpeedometerEnabled(true);
            navFragment.setSpeedLimitIconEnabled(true);
            navFragment.setTrafficPromptsEnabled(true);
            navFragment.setRecenterButtonEnabled(false); // we have our own big button

            NavigationApi.getNavigator(act, new NavigationApi.NavigatorListener() {
                @Override public void onNavigatorReady(Navigator nav) { act.runOnUiThread(() -> onNavigatorReady(nav)); }
                @Override public void onError(int errorCode) { act.runOnUiThread(() -> onNavigatorError(errorCode)); }
            });
        });
    }

    private RoadSnappedLocationProvider.LocationListener roadListener;

    private void onNavigatorReady(Navigator nav) {
        main.removeCallbacks(watchdog);
        starting = false;
        Log.i(TAG, "Navigator ready");
        navigator = nav;
        act.hideBanner();
        applyAudio();
        nav.addArrivalListener(event -> act.runOnUiThread(() -> {
            if (event.isFinalDestination()) onArrived();
        }));
        // Ego pose for the vehicle overlay (road-snapped, also reflects simulated driving).
        roadListener = new RoadSnappedLocationProvider.LocationListener() {
            @Override public void onLocationChanged(android.location.Location l) {
                act.runOnUiThread(() -> cars.setEgo(l.getLatitude(), l.getLongitude(), l.getBearing()));
            }
            @Override public void onRawLocationUpdate(android.location.Location l) { }
        };
        try {
            NavigationApi.getRoadSnappedLocationProvider(act.getApplication()).addLocationListener(roadListener);
        } catch (RuntimeException e) {
            Log.w(TAG, "road-snapped provider failed", e);
        }
        if (pendingPlace != null) {
            Place p = pendingPlace;
            pendingPlace = null;
            navigateTo(p);
        }
    }

    private void onNavigatorError(int code) {
        main.removeCallbacks(watchdog);
        starting = false;
        Log.e(TAG, "Navigator error code " + code);
        String msg;
        String btn = act.getString(R.string.retry);
        switch (code) {
            case NavigationApi.ErrorCode.NOT_AUTHORIZED: msg = act.getString(R.string.err_not_authorized); break;
            case NavigationApi.ErrorCode.TERMS_NOT_ACCEPTED: msg = act.getString(R.string.err_terms); btn = act.getString(R.string.err_terms_btn); break;
            case NavigationApi.ErrorCode.NETWORK_ERROR: msg = act.getString(R.string.err_network); break;
            case NavigationApi.ErrorCode.LOCATION_PERMISSION_MISSING: msg = act.getString(R.string.err_permission); break;
            default: msg = act.getString(R.string.err_init, code);
        }
        act.showBanner(msg, btn, this::startup);
    }

    // =====================================================================================
    // navigation
    // =====================================================================================
    @Override
    public void navigateTo(Place p) {
        if (navigator == null) {
            pendingPlace = p;
            Toast.makeText(act, R.string.not_ready, Toast.LENGTH_LONG).show();
            startup();
            return;
        }
        destination = p;
        act.showBanner(act.getString(R.string.routing, p.name), null, null);
        try {
            if (BuildConfig.DEBUG && simulate && debugOrigin != null) {
                navigator.getSimulator().setUserLocation(new LatLng(debugOrigin[0], debugOrigin[1]));
            }
            Waypoint wp = Waypoint.builder().setLatLng(p.lat, p.lng).setTitle(p.name).build();
            navigator.setDestination(wp,
                    new RoutingOptions().travelMode(RoutingOptions.TravelMode.DRIVING),
                    new DisplayOptions(),
                    desc -> act.runOnUiThread(() -> onRouteReady(desc.getRouteStatus())));
        } catch (RuntimeException e) {
            Log.e(TAG, "setDestination failed", e);
            act.showBanner(act.getString(R.string.route_other, e.getMessage()), act.getString(R.string.retry), () -> navigateTo(p));
        }
    }

    private void onRouteReady(Navigator.RouteStatus status) {
        if (status != Navigator.RouteStatus.OK) {
            Place p = destination;
            Log.w(TAG, "route status " + status.name());
            act.showBanner(routeErrorText(status), act.getString(R.string.retry), p == null ? null : () -> navigateTo(p));
            return;
        }
        act.hideBanner();
        applyAudio();
        navigator.startGuidance();
        act.setNavigating(true);
        if (googleMap != null) googleMap.followMyLocation(GoogleMap.CameraPerspective.TILTED);
        if (simulate) startSimulation();
    }

    private String routeErrorText(Navigator.RouteStatus s) {
        switch (s.name()) {
            case "NO_ROUTE_FOUND": return act.getString(R.string.route_no_route);
            case "NETWORK_ERROR": return act.getString(R.string.route_network);
            case "LOCATION_DISABLED": return act.getString(R.string.route_location_disabled);
            case "LOCATION_UNKNOWN": return act.getString(R.string.route_location_unknown);
            case "API_KEY_NOT_AUTHORIZED": return act.getString(R.string.route_key);
            default: return act.getString(R.string.route_other, s.name());
        }
    }

    @Override
    public void stopNavigation() {
        pendingPlace = null;
        if (navigator != null) {
            try {
                if (simulate) navigator.getSimulator().unsetUserLocation();
                navigator.stopGuidance();
                navigator.clearDestinations();
            } catch (RuntimeException e) {
                Log.w(TAG, "stop failed", e);
            }
        }
        destination = null;
        act.hideBanner();
        act.setNavigating(false);
    }

    private void onArrived() {
        Place p = destination;
        stopNavigation();
        act.onArrived(p);
    }

    private void applyAudio() {
        if (navigator == null) return;
        AudioGuidanceSettings.GuidanceMode mode = muted
                ? AudioGuidanceSettings.GuidanceMode.SILENT
                : AudioGuidanceSettings.GuidanceMode.VOICE_ALERTS_AND_GUIDANCE;
        // Voice language follows the device locale (SDK default).
        navigator.setAudioGuidanceSettings(AudioGuidanceSettings.builder().setGuidanceMode(mode).build());
    }

    private void startSimulation() {
        try {
            navigator.getSimulator().simulateLocationsAlongExistingRoute(new SimulationOptions().speedMultiplier(4f));
        } catch (RuntimeException e) {
            Log.w(TAG, "simulation failed", e);
        }
    }

    @Override
    public void recenter() {
        if (googleMap != null) googleMap.followMyLocation(GoogleMap.CameraPerspective.TILTED);
    }

    @Override
    public void showOverview() {
        if (navFragment != null) navFragment.showRouteOverview();
    }
}
