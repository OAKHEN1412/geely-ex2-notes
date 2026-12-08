package com.oakhen.nav;

import android.content.Context;
import android.location.Address;
import android.location.Geocoder;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Destination search: android.location.Geocoder first, Nominatim (OSM) as fallback.
 * Submit-only (no search-as-you-type); Nominatim is limited to 1 request/second.
 */
public final class PlaceSearch {
    public interface Callback {
        void onResults(List<Place> places, String source);
        void onError(String message);
    }

    private static final String NOMINATIM = "https://nominatim.openstreetmap.org/search";
    private final Context ctx;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private long lastNominatimMs;
    private int generation;

    public PlaceSearch(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public void search(String query, Callback cb) {
        final int gen = ++generation;
        exec.execute(() -> {
            List<Place> out = new ArrayList<>();
            String source = "Geocoder";
            String error = null;
            try {
                out = blockingSearch(query, 6);
                if (out.isEmpty()) source = "OpenStreetMap";
            } catch (IOException e) {
                error = e.getMessage();
            }
            final List<Place> res = out;
            final String src = res.isEmpty() ? "OpenStreetMap" : source;
            final String err = error;
            main.post(() -> {
                if (gen != generation) return;
                if (err != null && res.isEmpty()) cb.onError(err); else cb.onResults(res, src);
            });
        });
    }

    /** Geocoder (th + en), then Nominatim if nothing was found. Throws only if everything failed. */
    List<Place> blockingSearch(String query, int max) throws IOException {
        List<Place> out = new ArrayList<>();
        if (Geocoder.isPresent()) {
            for (Locale loc : new Locale[]{new Locale("th", "TH"), Locale.ENGLISH}) {
                try {
                    List<Address> list = new Geocoder(ctx, loc).getFromLocationName(query, max);
                    if (list != null) for (Address a : list) addIfNew(out, toPlace(a, query));
                } catch (IOException | RuntimeException e) {
                    // fall through to the next locale / Nominatim
                }
            }
        }
        if (!out.isEmpty()) return out;
        return nominatim(query, max);
    }

    private synchronized List<Place> nominatim(String query, int max) throws IOException {
        long wait = 1100 - (System.currentTimeMillis() - lastNominatimMs);
        if (wait > 0) {
            try { Thread.sleep(wait); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        }
        lastNominatimMs = System.currentTimeMillis();
        String url = NOMINATIM + "?format=jsonv2&accept-language=th,en&limit=" + max + "&q=" + URLEncoder.encode(query, "UTF-8");
        String body = Http.get(url); // same generic User-Agent, no personal data
        List<Place> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String display = o.optString("display_name");
                String name = o.optString("name");
                if (name.isEmpty()) name = display.contains(",") ? display.substring(0, display.indexOf(',')) : display;
                addIfNew(out, new Place(name, display, o.getDouble("lat"), o.getDouble("lon")));
            }
        } catch (org.json.JSONException e) {
            throw new IOException(e.getMessage(), e);
        }
        return out;
    }

    /** First hit for a free-text intent query. Blocking. */
    public Place firstMatch(String query) {
        try {
            List<Place> l = blockingSearch(query, 1);
            return l.isEmpty() ? null : l.get(0);
        } catch (IOException e) {
            return null;
        }
    }

    public void shutdown() {
        exec.shutdownNow();
    }

    private static void addIfNew(List<Place> out, Place p) {
        if (p == null) return;
        for (Place q : out) if (q.samePlaceAs(p)) return;
        out.add(p);
    }

    static Place toPlace(Address a, String query) {
        if (!a.hasLatitude() || !a.hasLongitude()) return null;
        String line0 = a.getMaxAddressLineIndex() >= 0 ? a.getAddressLine(0) : null;
        String name = a.getFeatureName();
        if (name == null || name.trim().isEmpty() || name.matches("[\\d\\s/.-]+")) {
            name = line0 != null && !line0.isEmpty() ? line0 : query;
        }
        return new Place(name, line0 != null ? line0 : "", a.getLatitude(), a.getLongitude());
    }
}
