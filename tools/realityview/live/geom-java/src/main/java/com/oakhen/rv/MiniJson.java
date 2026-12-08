package com.oakhen.rv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON reader (objects -> LinkedHashMap, arrays -> ArrayList, numbers -> Double, strings, booleans, null). Keeps the library free of Android / org.json deps. */
public final class MiniJson {
    private final String s;
    private int p;

    private MiniJson(String s) { this.s = s; }

    public static Object parse(String text) {
        MiniJson j = new MiniJson(text);
        j.ws();
        Object v = j.value();
        j.ws();
        if (j.p != j.s.length()) throw new IllegalArgumentException("trailing data at " + j.p);
        return v;
    }

    @SuppressWarnings("unchecked") public static Map<String, Object> obj(Object o) { return (Map<String, Object>) o; }
    @SuppressWarnings("unchecked") public static List<Object> arr(Object o) { return (List<Object>) o; }
    public static double num(Object o) { return ((Number) o).doubleValue(); }

    private void ws() { while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++; }

    private Object value() {
        char c = s.charAt(p);
        switch (c) {
            case '{': return object();
            case '[': return array();
            case '"': return string();
            case 't': p += 4; return Boolean.TRUE;
            case 'f': p += 5; return Boolean.FALSE;
            case 'n': p += 4; return null;
            default: return number();
        }
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        p++; ws();
        if (s.charAt(p) == '}') { p++; return m; }
        while (true) {
            ws(); String k = string(); ws();
            if (s.charAt(p++) != ':') throw new IllegalArgumentException("':' expected at " + p);
            ws(); m.put(k, value()); ws();
            char c = s.charAt(p++);
            if (c == '}') return m;
            if (c != ',') throw new IllegalArgumentException("',' expected at " + p);
        }
    }

    private List<Object> array() {
        List<Object> l = new ArrayList<>();
        p++; ws();
        if (s.charAt(p) == ']') { p++; return l; }
        while (true) {
            ws(); l.add(value()); ws();
            char c = s.charAt(p++);
            if (c == ']') return l;
            if (c != ',') throw new IllegalArgumentException("',' expected at " + p);
        }
    }

    private String string() {
        if (s.charAt(p++) != '"') throw new IllegalArgumentException("string expected at " + p);
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = s.charAt(p++);
            if (c == '"') return b.toString();
            if (c == '\\') {
                char e = s.charAt(p++);
                switch (e) {
                    case 'n': b.append('\n'); break;
                    case 't': b.append('\t'); break;
                    case 'r': b.append('\r'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'u': b.append((char) Integer.parseInt(s.substring(p, p + 4), 16)); p += 4; break;
                    default: b.append(e);
                }
            } else b.append(c);
        }
    }

    private Double number() {
        int st = p;
        while (p < s.length() && "+-0123456789.eEnaNIinfty".indexOf(s.charAt(p)) >= 0) p++;
        String t = s.substring(st, p);
        if (t.isEmpty()) throw new IllegalArgumentException("bad json at " + st);
        return Double.valueOf(t);                       // also accepts NaN / Infinity as python's json.dump may write them
    }
}
