package com.oakhen.nav;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

/** Up to {@link #MAX} recent destinations in SharedPreferences, newest first. */
public final class RecentStore {
    static final int MAX = 10;
    private static final String KEY = "recents";
    private final SharedPreferences prefs;

    public RecentStore(Context ctx) {
        prefs = ctx.getSharedPreferences("oakhen_nav", Context.MODE_PRIVATE);
    }

    public List<Place> load() {
        List<Place> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString(KEY, "[]"));
            for (int i = 0; i < arr.length() && out.size() < MAX; i++) out.add(Place.fromJson(arr.getJSONObject(i)));
        } catch (JSONException ignored) {
            // corrupt data: start over
        }
        return out;
    }

    public void add(Place p) {
        List<Place> list = load();
        for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).samePlaceAs(p)) list.remove(i);
        list.add(0, p);
        while (list.size() > MAX) list.remove(list.size() - 1);
        try {
            JSONArray arr = new JSONArray();
            for (Place q : list) arr.put(q.toJson());
            prefs.edit().putString(KEY, arr.toString()).apply();
        } catch (JSONException ignored) {
        }
    }
}
