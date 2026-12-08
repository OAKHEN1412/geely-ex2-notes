package com.oakhen.nav;

/** Flavor hook: osm flavor = MapLibre/OSRM backend. */
final class Backends {
    private Backends() { }

    static NavBackend create(MainActivity a) {
        return new OsmBackend(a);
    }
}
