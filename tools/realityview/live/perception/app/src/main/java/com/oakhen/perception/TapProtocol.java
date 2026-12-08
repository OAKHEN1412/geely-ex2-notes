package com.oakhen.perception;

import com.oakhen.rv.MiniJson;

import java.util.Map;

/**
 * Wire format of OAKHEN's LiveTap (devkit/.../LiveTap.java, 127.0.0.1:47810). Pure Java so it is unit-tested on the JVM.
 * <pre>
 *  -> "EX2LIVE 1 &lt;key|-&gt;"                       <- {"ok":true,"proto":1,"auth":"uid|key",...} | {"ok":false,"error":"auth"}
 *  -> "GET &lt;cam&gt; &lt;lastTs&gt;"                     <- {"ts","seq","cam","w","h","fmt","state","gear","speed","pdc":{"front","rear"},"len"} + len bytes YUYV
 *  -> "GET -1 &lt;lastTs&gt;"                    <- header only (len 0), never starts the camera; cam>=0 answers state "yield" (len 0) while LiveTap wants the GPU/camera left alone
 *  -> "BYE"
 * </pre>
 */
final class TapProtocol {
    private TapProtocol() {}

    static final int PORT = 47810;
    static final int GEAR_R = 2;

    static String hello(String key) {
        String k = key == null ? "" : key.trim();
        return "EX2LIVE 1 " + (k.isEmpty() || k.contains(" ") ? "-" : k);
    }

    static final int CAM_HEADER_ONLY = -1;

    static String request(int cam, long sinceTs) { return "GET " + cam + " " + Math.max(0, sinceTs); }

    static final class Hello {
        boolean ok; String auth, error;
    }

    static Hello parseHello(String line) {
        Hello h = new Hello();
        try {
            Map<String, Object> m = MiniJson.obj(MiniJson.parse(line));
            h.ok = Boolean.TRUE.equals(m.get("ok"));
            h.auth = str(m.get("auth"));
            h.error = str(m.get("error"));
        } catch (Throwable t) { h.ok = false; h.error = "bad hello: " + clip(line); }
        return h;
    }

    static final class Header {
        long ts, seq;
        int cam, w, h, len;
        String fmt, state;
        Integer gear, pdcFront, pdcRear;
        Double speed;

        boolean hasFrame() { return "ok".equals(state) && len > 0; }
        boolean yielded() { return "yield".equals(state); }
        /** payload is exactly one raw camera segment of the size the GPU path expects (w*h*2 bytes of YUYV) */
        boolean payloadMatches(int segW, int segH) { return len > 0 && w == segW && h == segH && len == segW * segH * 2 && "yuyv422".equals(fmt); }
        boolean reverse() { return "reverse".equals(state) || (gear != null && gear == GEAR_R); }
    }

    /** throws IllegalArgumentException on anything that is not a header object */
    static Header parseHeader(String line) {
        Object o;
        try { o = MiniJson.parse(line); } catch (Throwable t) { throw new IllegalArgumentException("bad header: " + clip(line)); }
        if (!(o instanceof Map)) throw new IllegalArgumentException("bad header: " + clip(line));
        Map<String, Object> m = MiniJson.obj(o);
        Header h = new Header();
        h.ts = lng(m.get("ts"), 0);
        h.seq = lng(m.get("seq"), 0);
        h.cam = (int) lng(m.get("cam"), 0);
        h.w = (int) lng(m.get("w"), 0);
        h.h = (int) lng(m.get("h"), 0);
        h.len = (int) lng(m.get("len"), 0);
        h.fmt = str(m.get("fmt"));
        h.state = str(m.get("state"));
        if (h.state == null) h.state = "unknown";
        h.gear = integer(m.get("gear"));
        h.speed = m.get("speed") instanceof Number ? ((Number) m.get("speed")).doubleValue() : null;
        if (m.get("pdc") instanceof Map) {
            Map<String, Object> p = MiniJson.obj(m.get("pdc"));
            h.pdcFront = integer(p.get("front"));
            h.pdcRear = integer(p.get("rear"));
        }
        if (h.len < 0) throw new IllegalArgumentException("negative len");
        if (h.len > 0 && (!"yuyv422".equals(h.fmt) || h.len != h.w * h.h * 2)) throw new IllegalArgumentException("unexpected frame " + h.w + "x" + h.h + " " + h.fmt + " len " + h.len);
        return h;
    }

    private static String str(Object o) { return o instanceof String ? (String) o : null; }
    private static long lng(Object o, long d) { return o instanceof Number ? Math.round(((Number) o).doubleValue()) : d; }
    private static Integer integer(Object o) {
        if (!(o instanceof Number)) return null;
        double d = ((Number) o).doubleValue();
        return Double.isNaN(d) || Double.isInfinite(d) ? null : (int) Math.round(d);
    }
    private static String clip(String s) { return s == null ? "null" : s.length() > 80 ? s.substring(0, 80) + "..." : s; }
}
