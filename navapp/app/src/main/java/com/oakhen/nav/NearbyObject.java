package com.oakhen.nav;

/** A detected object around the ego vehicle, in ego-relative metres. */
public final class NearbyObject {
    public final String id;
    public final String cls;       // "car", "truck", "bus", "motorcycle", ...
    public final double x;         // metres to the RIGHT of the ego heading
    public final double y;         // metres AHEAD of the ego
    public final double headingDeg; // heading relative to the ego heading, degrees clockwise

    public NearbyObject(String id, String cls, double x, double y, double headingDeg) {
        this.id = id;
        this.cls = cls;
        this.x = x;
        this.y = y;
        this.headingDeg = headingDeg;
    }

    /** Footprint length/width in metres by class. */
    public double length() {
        switch (cls) {
            case "truck": case "bus": return 9;
            case "motorcycle": return 2.1;
            default: return 4.5;
        }
    }

    public double width() {
        switch (cls) {
            case "truck": case "bus": return 2.5;
            case "motorcycle": return 0.8;
            default: return 1.9;
        }
    }

    public double height() {
        switch (cls) {
            case "truck": case "bus": return 3.2;
            case "motorcycle": return 1.4;
            default: return 1.5;
        }
    }

    /** Four footprint corners as {lat,lng}, rotated to the object's world heading. */
    public double[][] corners(double egoLat, double egoLng, double egoBearing) {
        double[] c = Geo.offset(egoLat, egoLng, egoBearing, x, y);
        double hb = egoBearing + headingDeg;
        double hl = length() / 2, hw = width() / 2;
        double[][] local = {{-hw, hl}, {hw, hl}, {hw, -hl}, {-hw, -hl}}; // (right, ahead) in the object's frame
        double[][] out = new double[4][];
        for (int i = 0; i < 4; i++) out[i] = Geo.offset(c[0], c[1], hb, local[i][0], local[i][1]);
        return out;
    }
}
