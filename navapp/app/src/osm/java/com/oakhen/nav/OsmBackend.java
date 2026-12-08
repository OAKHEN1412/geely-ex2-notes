package com.oakhen.nav;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.expressions.Expression;
import org.maplibre.android.style.layers.CircleLayer;
import org.maplibre.android.style.layers.FillExtrusionLayer;
import org.maplibre.android.style.layers.LineLayer;
import org.maplibre.android.style.layers.Property;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.layers.SymbolLayer;
import org.maplibre.android.style.sources.GeoJsonSource;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * osm flavor: MapLibre + OpenFreeMap tiles + OSRM routing + {@link GuidanceEngine}.
 * Guidance banner / bottom bar are drawn by MainActivity (this backend does not own the guidance UI).
 */
final class OsmBackend implements NavBackend {
    private static final String TAG = "OakhenNav";
    private static final String STYLE_DAY = "https://tiles.openfreemap.org/styles/liberty";
    private static final String STYLE_NIGHT = "https://tiles.openfreemap.org/styles/dark";
    private static final String EMPTY_FC = "{\"type\":\"FeatureCollection\",\"features\":[]}";
    private static final double SIM_SPEED_MPS = 25; // ~90 km/h

    private final MainActivity act;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final OsrmClient osrm = new OsrmClient();
    private final OsmVehicleOverlay overlay = new OsmVehicleOverlay();
    private final OverlayDriver cars = new OverlayDriver(overlay);
    private NavVoice voice;
    private LocationManager locationManager;

    // ---- map ----
    private MapView mapView;
    private MapLibreMap map;
    private Style style;
    private boolean mapSupported;
    private boolean night;
    private String routeJson = EMPTY_FC, meJson = EMPTY_FC, destJson = EMPTY_FC;
    private boolean following = true;
    private boolean firstFixCentered;

    // ---- navigation state ----
    private GuidanceEngine engine;
    private Place destination;
    private Place pendingPlace;         // waiting for a GPS fix
    private Location lastFix;
    private double lastBearing;
    private long lastRerouteMs;
    private boolean reroutePending;
    private int routeRequestId;
    private boolean simulate;
    private boolean simRunning;
    private double simAlong;
    private double[] debugOrigin;

    OsmBackend(MainActivity act) {
        this.act = act;
    }

    // =====================================================================================
    @Override
    public void begin(@Nullable Bundle saved) {
        MapLibre.getInstance(act);
        locationManager = (LocationManager) act.getSystemService(android.content.Context.LOCATION_SERVICE);
        voice = new NavVoice(act, englishAvailable ->
                Toast.makeText(act, englishAvailable ? R.string.tts_missing : R.string.tts_none, Toast.LENGTH_LONG).show());

        // MapLibre (OpenGL ES build) needs GLES 3.0; on a GLES 2.0-only device the native renderer
        // would crash, so skip the map and keep search/intent handling usable with a clear message.
        mapSupported = GlProbe.supportsEs3();
        night = isNightNow();
        if (mapSupported) {
            mapView = new MapView(act);
            act.mapContainer().addView(mapView, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mapView.onCreate(saved);
            mapView.getMapAsync(m -> {
                map = m;
                m.getUiSettings().setCompassEnabled(false);
                m.getUiSettings().setAttributionEnabled(true);
                m.addOnCameraMoveStartedListener(reason -> {
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) following = false;
                });
                loadStyle();
            });
            mapView.addOnDidFailLoadingMapListener(msg -> {
                Log.w(TAG, "map load failed: " + msg);
                act.showBanner(act.getString(R.string.err_map_load, msg), null, null);
                act.hideBannerLater(6000);
            });
        } else {
            act.showBanner(act.getString(R.string.err_gles), null, null);
        }
        act.ensureLocation(this::startLocation);
        main.postDelayed(nightCheck, 60_000);
    }

    @Override public boolean ownsGuidanceUi() { return false; }
    @Override public void onStart() { if (mapSupported) mapView.onStart(); cars.startLive(); }
    @Override public void onResume() { if (mapSupported) mapView.onResume(); }
    @Override public void onPause() { if (mapSupported) mapView.onPause(); }
    @Override public void onStop() { cars.stopLive(); if (mapSupported) mapView.onStop(); }
    @Override public void onLowMemory() { if (mapSupported) mapView.onLowMemory(); }
    @Override public void onSaveInstanceState(Bundle out) { if (mapSupported) mapView.onSaveInstanceState(out); }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        cars.stop();
        stopLocation();
        voice.shutdown();
        io.shutdownNow();
        if (mapSupported) mapView.onDestroy();
    }

    @Override public void setMuted(boolean muted) { voice.setMuted(muted); }
    @Override public void setDebugOrigin(double lat, double lng) {
        debugOrigin = new double[]{lat, lng};
        if (map != null && engine == null) map.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(lat, lng), 15));
    }
    @Override public void setFakeCars(boolean on) { cars.setEnabled(on); }

    // =====================================================================================
    // location
    // =====================================================================================
    private final LocationListener locationListener = new LocationListener() {
        @Override public void onLocationChanged(@NonNull Location l) { onRealFix(l); }
        @Override public void onProviderEnabled(@NonNull String p) { }
        @Override public void onProviderDisabled(@NonNull String p) { }
    };

    @SuppressLint("MissingPermission")
    private void startLocation() {
        if (locationManager == null) return;
        try {
            boolean any = false;
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                if (locationManager.getAllProviders().contains(p)) {
                    locationManager.requestLocationUpdates(p, 1000, 0, locationListener, Looper.getMainLooper());
                    any = true;
                    Location last = locationManager.getLastKnownLocation(p);
                    if (last != null && lastFix == null) onRealFix(last);
                }
            }
            if (!any || !locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                Toast.makeText(act, R.string.err_gps_off, Toast.LENGTH_LONG).show();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "location updates failed", e);
        }
    }

    private void stopLocation() {
        try { locationManager.removeUpdates(locationListener); } catch (RuntimeException ignored) { }
    }

    private void onRealFix(Location l) {
        lastFix = l;
        if (simRunning) return; // simulator drives the position
        float bearing = l.hasBearing() && l.getSpeed() > 1f ? l.getBearing() : (float) lastBearing;
        onPosition(l.getLatitude(), l.getLongitude(), bearing, l.hasSpeed() ? l.getSpeed() : 0);
        if (pendingPlace != null && engine == null) {
            Place p = pendingPlace;
            pendingPlace = null;
            navigateTo(p);
        }
    }

    // =====================================================================================
    // one position update (real or simulated)
    // =====================================================================================
    private void onPosition(double lat, double lng, double bearing, double speedMps) {
        lastBearing = bearing;
        meJson = pointJson(lat, lng, bearing);
        setSource("me-src", meJson);
        cars.setEgo(lat, lng, bearing);
        if (!firstFixCentered && map != null && engine == null) {
            firstFixCentered = true;
            map.moveCamera(CameraUpdateFactory.newCameraPosition(new CameraPosition.Builder()
                    .target(new LatLng(lat, lng)).zoom(15).tilt(0).bearing(0).build()));
        }
        if (engine == null) return;

        GuidanceEngine.State st = engine.update(lat, lng, speedMps, System.currentTimeMillis());
        if (!st.offRoute) {
            // Draw the car on the road, not on the raw fix.
            meJson = pointJson(st.snapLat, st.snapLng, bearing);
            setSource("me-src", meJson);
            cars.setEgo(st.snapLat, st.snapLng, bearing);
        }
        updateGuidanceUi(st, speedMps);
        for (ThaiText.Cue c : st.cues) {
            voice.speak(c);
            if (c.arrived) { onArrived(); return; }
        }
        if (following) followCamera(st.offRoute ? lat : st.snapLat, st.offRoute ? lng : st.snapLng, bearing, speedMps);
        if (st.reroute && !reroutePending) reroute(lat, lng);
    }

    private void followCamera(double lat, double lng, double bearing, double speedMps) {
        if (map == null) return;
        double zoom = speedMps > 25 ? 15.8 : speedMps > 14 ? 16.6 : 17.4;
        if (cars.isEnabled() || cars.isLive()) zoom += 1.8; // detections are car-sized: look closer so they are visible
        int h = mapView.getHeight();
        CameraPosition cp = new CameraPosition.Builder()
                .target(new LatLng(lat, lng)).zoom(zoom).tilt(60).bearing(bearing)
                .padding(0.0, h * 0.40, 0.0, 0.0).build();
        map.animateCamera(CameraUpdateFactory.newCameraPosition(cp), 900);
    }

    // =====================================================================================
    // routing
    // =====================================================================================
    @Override
    public void navigateTo(Place p) {
        double[] origin = origin();
        if (origin == null) {
            pendingPlace = p;
            act.showBanner(act.getString(R.string.waiting_gps), null, null);
            return;
        }
        final int id = ++routeRequestId;
        act.showBanner(act.getString(R.string.routing, p.name), null, null);
        io.execute(() -> {
            try {
                Route r = osrm.route(origin[0], origin[1], p.lat, p.lng);
                main.post(() -> { if (id == routeRequestId) startRoute(r, p); });
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "route failed", e);
                main.post(() -> {
                    if (id == routeRequestId) act.showBanner(act.getString(R.string.route_failed, e.getMessage()), act.getString(R.string.retry), () -> navigateTo(p));
                });
            }
        });
    }

    /** Current GPS fix, or (simulation only) the debug origin / map centre when no fix exists. */
    @Nullable private double[] origin() {
        if (BuildConfig.DEBUG && simulate && debugOrigin != null) return debugOrigin;
        if (lastFix != null) return new double[]{lastFix.getLatitude(), lastFix.getLongitude()};
        if (BuildConfig.DEBUG && simulate && map != null) {
            LatLng c = map.getCameraPosition().target;
            if (c != null) return new double[]{c.getLatitude(), c.getLongitude()};
        }
        return null;
    }

    private void startRoute(Route r, Place p) {
        act.hideBanner();
        destination = p;
        engine = new GuidanceEngine(r, lastRerouteMs);
        reroutePending = false;
        following = true;
        drawRoute(r, p);
        act.setNavigating(true);
        if (simulate) startSimulation(r, 0);
        else if (lastFix != null) onPosition(lastFix.getLatitude(), lastFix.getLongitude(), lastBearing, lastFix.getSpeed());
    }

    private void reroute(double lat, double lng) {
        reroutePending = true;
        lastRerouteMs = System.currentTimeMillis();
        engine.markRerouteRequested(lastRerouteMs);
        act.showBanner(act.getString(R.string.rerouting), null, null);
        voice.speakThai("ออกนอกเส้นทาง กำลังคำนวณเส้นทางใหม่", "Off route. Recalculating.");
        final Place p = destination;
        final int id = routeRequestId;
        io.execute(() -> {
            try {
                Route r = osrm.route(lat, lng, p.lat, p.lng);
                main.post(() -> {
                    if (id != routeRequestId || engine == null) return;
                    act.hideBanner();
                    engine = new GuidanceEngine(r, lastRerouteMs);
                    reroutePending = false;
                    drawRoute(r, p);
                    onPosition(lat, lng, lastBearing, 0);
                });
            } catch (IOException | RuntimeException e) {
                main.post(() -> {
                    reroutePending = false; // engine's 15 s cool-down paces the next attempt
                    act.showBanner(act.getString(R.string.reroute_failed, e.getMessage()), null, null);
                    act.hideBannerLater(5000);
                });
            }
        });
    }

    @Override
    public void stopNavigation() {
        routeRequestId++;
        stopSimulation();
        engine = null;
        destination = null;
        pendingPlace = null;
        routeJson = EMPTY_FC;
        destJson = EMPTY_FC;
        setSource("route-src", routeJson);
        setSource("dest-src", destJson);
        act.hideBanner();
        act.setNavigating(false);
        if (map != null) {
            LatLng c = lastFix != null ? new LatLng(lastFix.getLatitude(), lastFix.getLongitude()) : map.getCameraPosition().target;
            map.animateCamera(CameraUpdateFactory.newCameraPosition(
                    new CameraPosition.Builder().target(c).zoom(15).tilt(0).bearing(0).padding(0.0, 0.0, 0.0, 0.0).build()), 800);
        }
    }

    private void onArrived() {
        Place p = destination;
        stopNavigation();
        act.onArrived(p);
    }

    // ---- simulator (debug builds) ----
    private final Runnable simTick = new Runnable() {
        @Override public void run() {
            if (!simRunning || engine == null) return;
            Route r = engine.route();
            simAlong = Math.min(r.length, simAlong + SIM_SPEED_MPS * 0.25);
            double[] pt = r.pointAt(simAlong);
            onPosition(pt[0], pt[1], pt[2], SIM_SPEED_MPS);
            if (simRunning) main.postDelayed(this, 250);
        }
    };

    private void startSimulation(Route r, double from) {
        simRunning = true;
        simAlong = from;
        main.removeCallbacks(simTick);
        main.post(simTick);
    }

    private void stopSimulation() {
        simRunning = false;
        main.removeCallbacks(simTick);
    }

    @Override
    public void setSimulate(boolean on) {
        simulate = on;
        if (engine != null) {
            if (on) startSimulation(engine.route(), engine.progress());
            else stopSimulation();
        }
    }

    // =====================================================================================
    // map layers
    // =====================================================================================
    private boolean isNightNow() {
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return h < 6 || h >= 18;
    }

    private final Runnable nightCheck = new Runnable() {
        @Override public void run() {
            boolean n = isNightNow();
            if (n != night) { night = n; loadStyle(); }
            main.postDelayed(this, 60_000);
        }
    };

    private void loadStyle() {
        if (map == null) return;
        map.setStyle(new Style.Builder().fromUri(night ? STYLE_NIGHT : STYLE_DAY), s -> {
            style = s;
            installLayers(s);
            if (!firstFixCentered && lastFix != null && engine == null) {
                firstFixCentered = true;
                map.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(lastFix.getLatitude(), lastFix.getLongitude()), 15));
                meJson = pointJson(lastFix.getLatitude(), lastFix.getLongitude(), lastBearing);
                setSource("me-src", meJson);
            } else if (debugOrigin != null && engine == null) {
                map.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(debugOrigin[0], debugOrigin[1]), 15));
            }
        });
    }

    private void installLayers(Style s) {
        s.addImage("car-arrow", makeArrowBitmap());

        // 3D buildings: liberty already ships "building-3d"; the dark style has none, so add it.
        if (night && s.getLayer("building-3d") == null) {
            FillExtrusionLayer b = new FillExtrusionLayer("building-3d", "openmaptiles");
            b.setSourceLayer("building");
            b.setMinZoom(14f);
            b.setProperties(
                    PropertyFactory.fillExtrusionColor("#3a4150"),
                    PropertyFactory.fillExtrusionHeight(Expression.get("render_height")),
                    PropertyFactory.fillExtrusionBase(Expression.get("render_min_height")),
                    PropertyFactory.fillExtrusionOpacity(0.85f));
            if (s.getLayer("building") != null) s.addLayerAbove(b, "building"); else s.addLayer(b);
        } else if (s.getLayer("building-3d") != null) {
            s.getLayer("building-3d").setProperties(PropertyFactory.visibility(Property.VISIBLE));
        }

        s.addSource(new GeoJsonSource("route-src", routeJson));
        s.addSource(new GeoJsonSource("dest-src", destJson));
        s.addSource(new GeoJsonSource("me-src", meJson));
        s.addLayer(new LineLayer("route-casing", "route-src").withProperties(
                PropertyFactory.lineColor("#0B3D66"), PropertyFactory.lineWidth(13f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)));
        s.addLayer(new LineLayer("route-line", "route-src").withProperties(
                PropertyFactory.lineColor("#4FC3F7"), PropertyFactory.lineWidth(8f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)));
        s.addLayer(new CircleLayer("dest-circle", "dest-src").withProperties(
                PropertyFactory.circleRadius(10f), PropertyFactory.circleColor("#E53935"),
                PropertyFactory.circleStrokeColor("#FFFFFF"), PropertyFactory.circleStrokeWidth(3f)));
        overlay.install(s); // nearby vehicles (boxes) under the ego arrow
        s.addLayer(new SymbolLayer("me-layer", "me-src").withProperties(
                PropertyFactory.iconImage("car-arrow"),
                PropertyFactory.iconRotate(Expression.get("bearing")),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconSize(0.6f)));
    }

    private Bitmap makeArrowBitmap() {
        int sz = 96;
        Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Path path = new Path();
        path.moveTo(sz / 2f, 6);
        path.lineTo(sz - 14, sz - 10);
        path.lineTo(sz / 2f, sz - 28);
        path.lineTo(14, sz - 10);
        path.close();
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(0xFF4FC3F7);
        c.drawPath(path, fill);
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(6);
        stroke.setColor(0xFFFFFFFF);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(path, stroke);
        return bmp;
    }

    private void setSource(String id, String json) {
        if (style == null) return;
        GeoJsonSource s = style.getSourceAs(id);
        if (s != null) s.setGeoJson(json);
    }

    private static String pointJson(double lat, double lng, double bearing) {
        return String.format(Locale.US, "{\"type\":\"Feature\",\"properties\":{\"bearing\":%.1f},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%.6f,%.6f]}}",
                bearing, lng, lat);
    }

    private void drawRoute(Route r, Place dest) {
        StringBuilder sb = new StringBuilder("{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[");
        for (int i = 0; i < r.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format(Locale.US, "[%.6f,%.6f]", r.lng[i], r.lat[i]));
        }
        sb.append("]}}");
        routeJson = sb.toString();
        destJson = pointJson(dest.lat, dest.lng, 0);
        setSource("route-src", routeJson);
        setSource("dest-src", destJson);
    }

    @Override
    public void showOverview() {
        if (map == null || engine == null) return;
        following = false;
        Route r = engine.route();
        LatLngBounds.Builder b = new LatLngBounds.Builder();
        for (int i = 0; i < r.size(); i++) b.include(new LatLng(r.lat[i], r.lng[i]));
        map.animateCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 0.0, 0.0, 120, 220, 200, 160), 900);
    }

    @Override
    public void recenter() {
        following = true;
        if (map == null) return;
        if (engine != null && lastFix != null) onPosition(lastFix.getLatitude(), lastFix.getLongitude(), lastBearing, lastFix.getSpeed());
        else if (lastFix != null) map.animateCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(lastFix.getLatitude(), lastFix.getLongitude()), 15), 600);
    }

    // =====================================================================================
    private void updateGuidanceUi(GuidanceEngine.State st, double speedMps) {
        String arrow = "", dist = "", text = "";
        if (st.next != null) {
            arrow = ThaiText.arrow(st.next.type, st.next.modifier);
            text = ThaiText.instruction(st.next);
            dist = ThaiText.distance(st.distToManeuver);
        }
        act.showGuidance(arrow, dist, text,
                String.format(Locale.US, "%d %s", Math.round(speedMps * 3.6), act.getString(R.string.unit_kmh)),
                String.format(Locale.US, "%.1f %s · %d %s", st.remaining / 1000.0, act.getString(R.string.unit_km),
                        Math.max(1, Math.round(st.remainingSec / 60.0)), act.getString(R.string.unit_min)),
                act.getString(R.string.eta_prefix) + " "
                        + new SimpleDateFormat("HH:mm", Locale.US).format(new Date(System.currentTimeMillis() + (long) (st.remainingSec * 1000))));
    }
}
