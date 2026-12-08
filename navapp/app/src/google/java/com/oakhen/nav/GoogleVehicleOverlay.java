package com.oakhen.nav;

import android.graphics.Color;

import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.Polygon;
import com.google.android.gms.maps.model.PolygonOptions;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** google flavor: nearby objects as rotated footprint polygons on the GoogleMap, reused per object id. */
final class GoogleVehicleOverlay implements VehicleOverlay {
    private GoogleMap map;
    private final Map<String, Polygon> polygons = new HashMap<>();

    void attach(GoogleMap m) {
        map = m;
    }

    @Override
    public void update(List<NearbyObject> objects, double egoLat, double egoLng, double egoBearing) {
        if (map == null) return;
        Set<String> seen = new HashSet<>();
        for (NearbyObject o : objects) {
            seen.add(o.id);
            double[][] c = o.corners(egoLat, egoLng, egoBearing);
            List<LatLng> pts = new ArrayList<>(4);
            for (double[] p : c) pts.add(new LatLng(p[0], p[1]));
            Polygon poly = polygons.get(o.id);
            if (poly == null) {
                polygons.put(o.id, map.addPolygon(new PolygonOptions().addAll(pts)
                        .fillColor(fill(o.cls)).strokeColor(Color.WHITE).strokeWidth(3f).zIndex(10f)));
            } else {
                poly.setPoints(pts);
            }
        }
        for (java.util.Iterator<Map.Entry<String, Polygon>> it = polygons.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Polygon> e = it.next();
            if (!seen.contains(e.getKey())) { e.getValue().remove(); it.remove(); }
        }
    }

    @Override
    public void clear() {
        for (Polygon p : polygons.values()) p.remove();
        polygons.clear();
    }

    private static int fill(String cls) {
        switch (cls) {
            case "truck": case "bus": return 0xE6FFD54F;
            case "motorcycle": return 0xE6BA68C8;
            default: return 0xE6FF8A65;
        }
    }
}
