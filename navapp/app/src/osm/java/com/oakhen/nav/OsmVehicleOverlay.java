package com.oakhen.nav;

import org.maplibre.android.maps.Style;
import org.maplibre.android.style.expressions.Expression;
import org.maplibre.android.style.layers.FillExtrusionLayer;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;

import java.util.List;
import java.util.Locale;

/** osm flavor: nearby objects as extruded boxes (fill-extrusion), one polygon per object. */
final class OsmVehicleOverlay implements VehicleOverlay {
    private static final String EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}";
    private String json = EMPTY;
    private GeoJsonSource source;

    /** (Re)creates the source + layer; call after every style load. */
    void install(Style s) {
        source = new GeoJsonSource("veh-src", json);
        s.addSource(source);
        FillExtrusionLayer l = new FillExtrusionLayer("veh-layer", "veh-src");
        l.setProperties(
                PropertyFactory.fillExtrusionColor(Expression.toColor(Expression.get("color"))),
                PropertyFactory.fillExtrusionHeight(Expression.get("h")),
                PropertyFactory.fillExtrusionBase(0f),
                PropertyFactory.fillExtrusionOpacity(0.95f));
        s.addLayer(l);
    }

    @Override
    public void update(List<NearbyObject> objects, double egoLat, double egoLng, double egoBearing) {
        StringBuilder sb = new StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[");
        boolean first = true;
        for (NearbyObject o : objects) {
            double[][] c = o.corners(egoLat, egoLng, egoBearing);
            if (!first) sb.append(',');
            first = false;
            sb.append(String.format(Locale.US, "{\"type\":\"Feature\",\"properties\":{\"id\":\"%s\",\"color\":\"%s\",\"h\":%.1f},"
                    + "\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[", o.id, color(o.cls), o.height()));
            for (int i = 0; i <= 4; i++) {
                double[] p = c[i % 4];
                if (i > 0) sb.append(',');
                sb.append(String.format(Locale.US, "[%.7f,%.7f]", p[1], p[0]));
            }
            sb.append("]]}}");
        }
        json = sb.append("]}").toString();
        if (source != null) source.setGeoJson(json);
    }

    @Override
    public void clear() {
        json = EMPTY;
        if (source != null) source.setGeoJson(json);
    }

    private static String color(String cls) {
        switch (cls) {
            case "truck": case "bus": return "#FFD54F";
            case "motorcycle": return "#BA68C8";
            default: return "#FF8A65";
        }
    }
}
