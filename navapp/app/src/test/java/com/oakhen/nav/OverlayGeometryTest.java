package com.oakhen.nav;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.List;

public class OverlayGeometryTest {
    private static final double LAT = 13.75, LNG = 100.5;

    @Test public void offsetAheadWhenHeadingNorth() {
        double[] p = Geo.offset(LAT, LNG, 0, 0, 100);
        assertEquals(100, Geo.distance(LAT, LNG, p[0], p[1]), 0.5);
        assertEquals(0, Geo.bearing(LAT, LNG, p[0], p[1]), 0.5);
    }

    @Test public void offsetRightWhenHeadingEast() {
        double[] p = Geo.offset(LAT, LNG, 90, 50, 0);  // right of an eastbound car = south
        assertEquals(50, Geo.distance(LAT, LNG, p[0], p[1]), 0.5);
        assertEquals(180, Geo.bearing(LAT, LNG, p[0], p[1]), 0.5);
    }

    @Test public void footprintHasCarSize() {
        NearbyObject o = new NearbyObject("a", "car", 0, 20, 0);
        double[][] c = o.corners(LAT, LNG, 0);
        assertEquals(o.width(), Geo.distance(c[0][0], c[0][1], c[1][0], c[1][1]), 0.1);
        assertEquals(o.length(), Geo.distance(c[1][0], c[1][1], c[2][0], c[2][1]), 0.1);
    }

    @Test public void footprintRotatesWithHeading() {
        // object heading 90 deg relative to a north-facing ego: it points east, so its long side is E-W
        NearbyObject o = new NearbyObject("a", "car", 0, 20, 90);
        double[][] c = o.corners(LAT, LNG, 0);
        double bearingLong = Geo.bearing(c[1][0], c[1][1], c[2][0], c[2][1]);
        assertTrue(Math.abs(bearingLong - 90) < 1 || Math.abs(bearingLong - 270) < 1);
    }

    @Test public void fakeSourceOrbitsThreeStableObjects() {
        FakeVehicleSource f = new FakeVehicleSource();
        List<NearbyObject> a = f.at(0), b = f.at(5000);
        assertEquals(3, a.size());
        assertEquals(a.get(1).id, b.get(1).id);
        assertNotEquals(a.get(0).x, b.get(0).x, 1e-6);
        for (NearbyObject o : b) assertTrue(Math.hypot(o.x, o.y) > 12);
    }
}
