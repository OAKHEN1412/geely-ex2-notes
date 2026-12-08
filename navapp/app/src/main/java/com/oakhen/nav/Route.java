package com.oakhen.nav;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** A driving route: geometry + OSRM maneuver steps. Pure Java (+org.json). */
public final class Route {
    public static final class Step {
        public final String type;      // OSRM maneuver.type
        public final String modifier;  // OSRM maneuver.modifier, may be ""
        public final int exit;         // roundabout exit number, 0 if none
        public final String name;      // road name after the maneuver, may be ""
        public final double distance;  // metres of this step
        public final double duration;  // seconds
        /** Metres along the route geometry where this step (its maneuver) starts. */
        public double startAlong;

        public Step(String type, String modifier, int exit, String name, double distance, double duration) {
            this.type = type == null ? "" : type;
            this.modifier = modifier == null ? "" : modifier;
            this.exit = exit;
            this.name = name == null ? "" : name;
            this.distance = distance;
            this.duration = duration;
        }
    }

    public final double[] lat, lng;
    /** cum[i] = metres from the start to vertex i. */
    public final double[] cum;
    public final List<Step> steps;
    public final double length;     // metres of the geometry
    public final double duration;   // seconds

    public Route(double[] lat, double[] lng, List<Step> steps, double duration) {
        this.lat = lat;
        this.lng = lng;
        this.steps = steps;
        this.duration = duration;
        cum = new double[lat.length];
        for (int i = 1; i < lat.length; i++) cum[i] = cum[i - 1] + Geo.distance(lat[i - 1], lng[i - 1], lat[i], lng[i]);
        length = lat.length == 0 ? 0 : cum[lat.length - 1];
        // Place step starts along the geometry (OSRM step distances sum to ~ the geometry length).
        double sum = 0;
        for (Step s : steps) sum += s.distance;
        double scale = sum > 0 ? length / sum : 1;
        double acc = 0;
        for (Step s : steps) {
            s.startAlong = acc * scale;
            acc += s.distance;
        }
        if (!steps.isEmpty()) steps.get(steps.size() - 1).startAlong = length; // arrive step sits at the end
    }

    public int size() {
        return lat.length;
    }

    /** Position at `along` metres: {lat, lng, bearing}. */
    public double[] pointAt(double along) {
        if (lat.length == 0) return new double[]{0, 0, 0};
        if (along <= 0) return new double[]{lat[0], lng[0], lat.length > 1 ? Geo.bearing(lat[0], lng[0], lat[1], lng[1]) : 0};
        int n = lat.length;
        if (along >= length) {
            int j = n - 1;
            return new double[]{lat[j], lng[j], n > 1 ? Geo.bearing(lat[j - 1], lng[j - 1], lat[j], lng[j]) : 0};
        }
        int i = 0;
        while (i < n - 2 && cum[i + 1] < along) i++;
        double seg = cum[i + 1] - cum[i];
        double t = seg == 0 ? 0 : (along - cum[i]) / seg;
        return new double[]{
                lat[i] + (lat[i + 1] - lat[i]) * t,
                lng[i] + (lng[i + 1] - lng[i]) * t,
                Geo.bearing(lat[i], lng[i], lat[i + 1], lng[i + 1])};
    }

    /** Parses an OSRM /route/v1 response requested with geometries=polyline6 and steps=true. */
    public static Route fromOsrm(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        if (!"Ok".equals(root.optString("code"))) throw new JSONException("OSRM: " + root.optString("code") + " " + root.optString("message"));
        JSONObject r = root.getJSONArray("routes").getJSONObject(0);
        double[][] g = Geo.decodePolyline(r.getString("geometry"), 6);
        List<Step> steps = new ArrayList<>();
        JSONArray legs = r.getJSONArray("legs");
        for (int l = 0; l < legs.length(); l++) {
            JSONArray st = legs.getJSONObject(l).getJSONArray("steps");
            for (int i = 0; i < st.length(); i++) {
                JSONObject s = st.getJSONObject(i);
                JSONObject m = s.getJSONObject("maneuver");
                steps.add(new Step(m.optString("type"), m.optString("modifier"), m.optInt("exit", 0),
                        s.optString("name"), s.optDouble("distance", 0), s.optDouble("duration", 0)));
            }
        }
        return new Route(g[0], g[1], steps, r.optDouble("duration", 0));
    }
}
