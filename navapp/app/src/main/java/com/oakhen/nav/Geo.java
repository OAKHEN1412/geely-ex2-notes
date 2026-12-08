package com.oakhen.nav;

/** Small geodesy helpers (metres / degrees). Pure Java. */
public final class Geo {
    private static final double R = 6371008.8;

    private Geo() { }

    public static double distance(double lat1, double lng1, double lat2, double lng2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * R * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /** Initial bearing 0..360 degrees clockwise from north. */
    public static double bearing(double lat1, double lng1, double lat2, double lng2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2), dl = Math.toRadians(lng2 - lng1);
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    /**
     * Projects P onto segment AB in a local flat frame centred on A.
     * Returns {t in [0,1], distance from P to the projection in metres}.
     */
    public static double[] project(double pLat, double pLng, double aLat, double aLng, double bLat, double bLng) {
        double kx = Math.cos(Math.toRadians(aLat)) * Math.PI / 180 * R;
        double ky = Math.PI / 180 * R;
        double bx = (bLng - aLng) * kx, by = (bLat - aLat) * ky;
        double px = (pLng - aLng) * kx, py = (pLat - aLat) * ky;
        double len2 = bx * bx + by * by;
        double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, (px * bx + py * by) / len2));
        double dx = px - t * bx, dy = py - t * by;
        return new double[]{t, Math.sqrt(dx * dx + dy * dy)};
    }

    /**
     * Point at ego-relative offset: x metres to the right of the ego heading, y metres ahead.
     * Returns {lat, lng}.
     */
    public static double[] offset(double lat, double lng, double egoBearingDeg, double x, double y) {
        double b = Math.toRadians(egoBearingDeg);
        double east = y * Math.sin(b) + x * Math.cos(b);
        double north = y * Math.cos(b) - x * Math.sin(b);
        double dLat = north / (Math.PI / 180 * R);
        double dLng = east / (Math.PI / 180 * R * Math.cos(Math.toRadians(lat)));
        return new double[]{lat + dLat, lng + dLng};
    }

    /** Decodes a Google/OSRM encoded polyline. precision = 5 or 6. Returns {lat[], lng[]}. */
    public static double[][] decodePolyline(String s, int precision) {
        double f = Math.pow(10, precision);
        java.util.ArrayList<double[]> pts = new java.util.ArrayList<>();
        int i = 0, lat = 0, lng = 0;
        while (i < s.length()) {
            for (int k = 0; k < 2; k++) {
                int shift = 0, result = 0, b;
                do {
                    b = s.charAt(i++) - 63;
                    result |= (b & 0x1f) << shift;
                    shift += 5;
                } while (b >= 0x20 && i < s.length());
                int d = (result & 1) != 0 ? ~(result >> 1) : (result >> 1);
                if (k == 0) lat += d; else lng += d;
            }
            pts.add(new double[]{lat / f, lng / f});
        }
        double[][] out = new double[2][pts.size()];
        for (int n = 0; n < pts.size(); n++) {
            out[0][n] = pts.get(n)[0];
            out[1][n] = pts.get(n)[1];
        }
        return out;
    }

    /** Encoder, used by tests to build fixtures. */
    public static String encodePolyline(double[] lat, double[] lng, int precision) {
        double f = Math.pow(10, precision);
        StringBuilder sb = new StringBuilder();
        long pl = 0, pg = 0;
        for (int i = 0; i < lat.length; i++) {
            long la = Math.round(lat[i] * f), ln = Math.round(lng[i] * f);
            enc(sb, la - pl);
            enc(sb, ln - pg);
            pl = la;
            pg = ln;
        }
        return sb.toString();
    }

    private static void enc(StringBuilder sb, long v) {
        v = v < 0 ? ~(v << 1) : v << 1;
        while (v >= 0x20) {
            sb.append((char) ((0x20 | (v & 0x1f)) + 63));
            v >>= 5;
        }
        sb.append((char) (v + 63));
    }
}
