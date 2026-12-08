package com.oakhen.nav;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * OSRM route requests. The public demo server is for light personal use: requests are made
 * only when navigation starts or on a reroute, and identical requests are served from a cache.
 */
public final class OsrmClient {
    /** Change this one constant to point at your own OSRM server. */
    public static final String BASE_URL = "https://router.project-osrm.org";
    private static final long CACHE_MS = 10 * 60_000;

    private static final class CacheEntry { final String json; final long at; CacheEntry(String j, long a) { json = j; at = a; } }

    private final Map<String, CacheEntry> cache = new LinkedHashMap<String, CacheEntry>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> e) { return size() > 8; }
    };

    static String url(double fromLat, double fromLng, double toLat, double toLng) {
        return String.format(Locale.US, "%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?steps=true&overview=full&geometries=polyline6&alternatives=false",
                BASE_URL, fromLng, fromLat, toLng, toLat);
    }

    /** Blocking; call off the main thread. Throws IOException / JSONException-wrapped IOException. */
    public Route route(double fromLat, double fromLng, double toLat, double toLng) throws IOException {
        String key = String.format(Locale.US, "%.4f,%.4f;%.5f,%.5f", fromLat, fromLng, toLat, toLng);
        String json;
        synchronized (cache) {
            CacheEntry e = cache.get(key);
            json = e != null && System.currentTimeMillis() - e.at < CACHE_MS ? e.json : null;
        }
        if (json == null) {
            String u = url(fromLat, fromLng, toLat, toLng);
            json = Http.get(u);
            synchronized (cache) { cache.put(key, new CacheEntry(json, System.currentTimeMillis())); }
        }
        try {
            return Route.fromOsrm(json);
        } catch (org.json.JSONException ex) {
            synchronized (cache) { cache.remove(key); }
            throw new IOException(ex.getMessage(), ex);
        }
    }
}
