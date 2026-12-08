package com.oakhen.perception;

import java.util.List;
import java.util.Locale;

/**
 * NDJSON frame for navapp's LiveObjectFeed (127.0.0.1:47820), one line per frame:
 * {"t":epochMs,"objs":[{"id":"7","cls":"car","x":-1.8,"y":12.4,"h":90}],"pdc":{"front":cm|null,"rear":cm|null},"gear":8,"speed":12.3}
 * x = metres right, y = metres ahead (ego frame), h = heading relative to ego, degrees clockwise (NearbyObject.headingDeg).
 * pdc / gear / speed are always written (null when unknown) - the agreed extension of the frame.
 */
final class FeedCodec {
    private FeedCodec() {}

    static final class Obj {
        final String id, cls; final double x, y, h;
        Obj(String id, String cls, double x, double y, double h) { this.id = id; this.cls = cls; this.x = x; this.y = y; this.h = h; }
    }

    static String frame(long t, List<Obj> objs, Integer pdcFront, Integer pdcRear, Integer gear, Double speed) {
        StringBuilder b = new StringBuilder(64 + 64 * objs.size());
        b.append("{\"t\":").append(t).append(",\"objs\":[");
        for (int i = 0; i < objs.size(); i++) {
            Obj o = objs.get(i);
            if (i > 0) b.append(',');
            b.append("{\"id\":");
            str(b, o.id);
            b.append(",\"cls\":");
            str(b, o.cls);
            b.append(",\"x\":").append(num(o.x, 2)).append(",\"y\":").append(num(o.y, 2)).append(",\"h\":").append(num(o.h, 0)).append('}');
        }
        b.append("],\"pdc\":{\"front\":").append(pdcFront == null ? "null" : pdcFront.toString())
         .append(",\"rear\":").append(pdcRear == null ? "null" : pdcRear.toString()).append('}');
        b.append(",\"gear\":").append(gear == null ? "null" : gear.toString());
        b.append(",\"speed\":").append(speed == null || speed.isNaN() || speed.isInfinite() ? "null" : num(speed, 1));
        return b.append('}').toString();
    }

    /** finite number with at most `dp` decimals, no exponent, "-0" normalised; non-finite -> 0 */
    static String num(double v, int dp) {
        if (Double.isNaN(v) || Double.isInfinite(v)) v = 0;
        String s = String.format(Locale.US, "%." + dp + "f", v);
        if (dp > 0) { s = s.replaceAll("0+$", ""); if (s.endsWith(".")) s = s.substring(0, s.length() - 1); }
        return s.equals("-0") ? "0" : s;
    }

    static void str(StringBuilder b, String s) {
        b.append('"');
        if (s != null) for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format(Locale.US, "\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }
}
