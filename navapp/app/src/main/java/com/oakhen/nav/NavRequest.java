package com.oakhen.nav;

import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A request to navigate, parsed from the intent API. Either a coordinate (lat/lng, optional
 * name) or a free-text query that still has to be geocoded. Pure Java so it can be unit tested.
 *
 * Contract:
 *  (a) action com.oakhen.nav.NAVIGATE with double extras lat, lng and optional string name
 *  (b) geo:lat,lng?q=...            (also geo:0,0?q=lat,lng(label) and geo:0,0?q=free text)
 *  (c) google.navigation:q=lat,lng  (q may also be free text)
 */
public final class NavRequest {
    public static final String ACTION_NAVIGATE = "com.oakhen.nav.NAVIGATE";

    public final boolean hasCoords;
    public final double lat;
    public final double lng;
    /** Display name for coordinates, or the text to geocode when !hasCoords. May be null. */
    public final String name;

    private NavRequest(boolean hasCoords, double lat, double lng, String name) {
        this.hasCoords = hasCoords;
        this.lat = lat;
        this.lng = lng;
        this.name = name;
    }

    public static NavRequest coords(double lat, double lng, String name) {
        return new NavRequest(true, lat, lng, blankToNull(name));
    }

    public static NavRequest query(String text) {
        return new NavRequest(false, 0, 0, text);
    }

    // ---- (a) explicit action ------------------------------------------------------------
    /** Extras may be Double/Float/Integer/String; returns null when lat/lng are missing or invalid. */
    public static NavRequest fromExtras(Object lat, Object lng, Object name) {
        Double la = toDouble(lat);
        Double ln = toDouble(lng);
        if (la == null || ln == null || !validCoords(la, ln)) return null;
        return coords(la, ln, name == null ? null : name.toString());
    }

    // ---- (b)/(c) URIs --------------------------------------------------------------------
    public static NavRequest fromUri(String uri) {
        if (uri == null) return null;
        String lower = uri.toLowerCase(Locale.ROOT);
        if (lower.startsWith("geo:")) return parseGeo(uri.substring(4));
        if (lower.startsWith("google.navigation:")) return parseGoogleNavigation(uri.substring("google.navigation:".length()));
        return null;
    }

    private static NavRequest parseGeo(String ssp) {
        String coordPart = ssp;
        String query = "";
        int qm = ssp.indexOf('?');
        if (qm >= 0) {
            coordPart = ssp.substring(0, qm);
            query = ssp.substring(qm + 1);
        }
        int semi = coordPart.indexOf(';');
        if (semi >= 0) coordPart = coordPart.substring(0, semi);
        String q = param(query, "q");

        Coord base = parseCoord(coordPart);
        boolean baseIsZero = base == null || (base.lat == 0 && base.lng == 0);
        Coord qc = q == null ? null : parseCoord(q);

        if (base != null && !baseIsZero) {
            // geo:lat,lng?q=label  (or q=lat,lng(label))
            String label = qc != null ? qc.label : q;
            return coords(base.lat, base.lng, label);
        }
        if (qc != null) return coords(qc.lat, qc.lng, qc.label);
        if (q != null && !q.trim().isEmpty()) return query(q.trim());
        return null;
    }

    private static NavRequest parseGoogleNavigation(String ssp) {
        String q = param(ssp, "q");
        if (q == null) return null;
        Coord c = parseCoord(q);
        if (c != null) return coords(c.lat, c.lng, c.label);
        return q.trim().isEmpty() ? null : query(q.trim());
    }

    // ---- helpers ---------------------------------------------------------------------------
    private static final Pattern COORD = Pattern.compile(
            "^\\s*(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)\\s*(?:\\((.*)\\))?\\s*$", Pattern.DOTALL);

    private static final class Coord {
        final double lat, lng;
        final String label;
        Coord(double lat, double lng, String label) { this.lat = lat; this.lng = lng; this.label = blankToNull(label); }
    }

    private static Coord parseCoord(String s) {
        if (s == null) return null;
        Matcher m = COORD.matcher(s);
        if (!m.matches()) return null;
        double la = Double.parseDouble(m.group(1));
        double ln = Double.parseDouble(m.group(2));
        if (!validCoords(la, ln)) return null;
        return new Coord(la, ln, m.group(3));
    }

    private static String param(String query, String key) {
        if (query == null) return null;
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            if (part.substring(0, eq).equalsIgnoreCase(key)) {
                try {
                    return URLDecoder.decode(part.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return part.substring(eq + 1);
                }
            }
        }
        return null;
    }

    private static Double toDouble(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        if (o instanceof String) {
            try { return Double.parseDouble(((String) o).trim()); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    private static boolean validCoords(double lat, double lng) {
        return !Double.isNaN(lat) && !Double.isNaN(lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180;
    }

    private static String blankToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }
}
