package com.oakhen.nav;

import java.util.List;

/**
 * Draws nearby detected vehicles on the map. Same contract in both flavors (osm: fill-extrusion
 * boxes, google: rotated polygons). A real source (e.g. a detector at ~5 Hz) just calls update().
 */
public interface VehicleOverlay {
    /**
     * @param objects    current detections, ego-relative; ids should be stable between calls
     * @param egoLat     ego latitude
     * @param egoLng     ego longitude
     * @param egoBearing ego heading in degrees clockwise from north
     */
    void update(List<NearbyObject> objects, double egoLat, double egoLng, double egoBearing);

    void clear();
}
