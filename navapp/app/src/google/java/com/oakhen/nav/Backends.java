package com.oakhen.nav;

/** Flavor hook: google flavor = Navigation SDK backend. */
final class Backends {
    private Backends() { }

    static NavBackend create(MainActivity a) {
        return new GoogleBackend(a);
    }
}
