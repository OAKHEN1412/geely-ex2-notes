package com.oakhen.nav;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Collections;
import java.util.List;

public class ParkLogicTest {
    private static final List<NearbyObject> NONE = Collections.emptyList();
    private static List<NearbyObject> at(double x, double y) {
        return Collections.singletonList(new NearbyObject("1", "car", x, y, 0));
    }

    @Test public void colorBands() {
        assertEquals(ParkLogic.GRAY, ParkLogic.colorForCm(151));
        assertEquals(ParkLogic.YELLOW, ParkLogic.colorForCm(150));
        assertEquals(ParkLogic.YELLOW, ParkLogic.colorForCm(80));
        assertEquals(ParkLogic.ORANGE, ParkLogic.colorForCm(79));
        assertEquals(ParkLogic.ORANGE, ParkLogic.colorForCm(40));
        assertEquals(ParkLogic.RED, ParkLogic.colorForCm(39));
        assertEquals(ParkLogic.RED, ParkLogic.colorForCm(0));
    }

    @Test public void validPdc() {
        assertFalse(ParkLogic.validPdc(null));
        assertFalse(ParkLogic.validPdc(511));
        assertFalse(ParkLogic.validPdc(-1));
        assertTrue(ParkLogic.validPdc(0));
        assertTrue(ParkLogic.validPdc(510));
    }

    @Test public void showOnPdcUnder200() {
        assertTrue(ParkLogic.shouldShow(8, 3.0, 199, null, NONE));
        assertTrue(ParkLogic.shouldShow(4, 0.0, null, 60, NONE));
        assertFalse(ParkLogic.shouldShow(8, 3.0, 200, 511, NONE));
        assertFalse(ParkLogic.shouldShow(8, 3.0, null, null, NONE));
    }

    @Test public void showOnNearObject() {
        assertTrue(ParkLogic.shouldShow(8, 2.0, null, null, at(3, 4)));   // 5 m
        assertFalse(ParkLogic.shouldShow(8, 2.0, null, null, at(5, 5)));  // 7.07 m
    }

    @Test public void hiddenInReverseAndWhenFast() {
        assertFalse(ParkLogic.shouldShow(2, 0.0, 30, 30, at(1, 1)));      // R: native camera wins
        assertFalse(ParkLogic.shouldShow(8, 8.0, 30, 30, at(1, 1)));      // too fast
        assertTrue(ParkLogic.shouldShow(8, 7.9, 30, null, NONE));
        assertTrue(ParkLogic.shouldShow(8, null, 30, null, NONE));        // unknown speed: allowed
        assertFalse(ParkLogic.shouldShow(null, null, 30, null, NONE));    // unknown gear: hidden (fail closed)
        assertFalse(ParkLogic.shouldShow(null, 0.0, 30, 30, at(1, 1)));
        assertFalse(ParkLogic.shouldShow(7, 0.0, 30, null, NONE));        // unrecognised code: hidden
        assertTrue(ParkLogic.shouldShow(4, 0.0, 30, null, NONE));         // P
        assertTrue(ParkLogic.shouldShow(0, 0.0, 30, null, NONE));         // N
    }

    @Test public void scaleFitsEightMetres() {
        float s = ParkLogic.pxPerMetre(360, 14);
        assertEquals(20.75f, s, 1e-4);
        assertTrue(180 + 8 * s <= 360);
        assertEquals(8.0, ParkLogic.clampM(20), 0);
        assertEquals(-8.0, ParkLogic.clampM(-20), 0);
        assertEquals(1.5, ParkLogic.clampM(1.5), 0);
    }
}
