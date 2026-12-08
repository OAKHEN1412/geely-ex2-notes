package com.oakhen.nav;

import org.json.JSONException;
import org.json.JSONObject;

/** A destination: name + address + coordinates. */
public final class Place {
    public final String name;
    public final String address;
    public final double lat;
    public final double lng;

    public Place(String name, String address, double lat, double lng) {
        this.name = name;
        this.address = address;
        this.lat = lat;
        this.lng = lng;
    }

    /** Same spot (about 1 m) counts as the same place for the recents list. */
    public boolean samePlaceAs(Place o) {
        return Math.abs(lat - o.lat) < 1e-5 && Math.abs(lng - o.lng) < 1e-5;
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("name", name).put("address", address).put("lat", lat).put("lng", lng);
    }

    static Place fromJson(JSONObject o) throws JSONException {
        return new Place(o.optString("name"), o.optString("address"), o.getDouble("lat"), o.getDouble("lng"));
    }
}
