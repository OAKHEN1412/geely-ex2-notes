package com.oakhen.nav;

import static org.junit.Assert.*;

import org.junit.Test;

public class NavRequestTest {
    @Test public void extras_doubles() {
        NavRequest r = NavRequest.fromExtras(13.7563, 100.5018, "Bangkok");
        assertTrue(r.hasCoords);
        assertEquals(13.7563, r.lat, 1e-9);
        assertEquals(100.5018, r.lng, 1e-9);
        assertEquals("Bangkok", r.name);
    }

    @Test public void extras_stringsAndMissingName() {
        NavRequest r = NavRequest.fromExtras("13.5", " 100.25 ", null);
        assertEquals(13.5, r.lat, 1e-9);
        assertEquals(100.25, r.lng, 1e-9);
        assertNull(r.name);
    }

    @Test public void extras_invalid() {
        assertNull(NavRequest.fromExtras(null, 100.0, null));
        assertNull(NavRequest.fromExtras(91.0, 100.0, null));
        assertNull(NavRequest.fromExtras(10.0, 181.0, null));
        assertNull(NavRequest.fromExtras("abc", 1.0, null));
    }

    @Test public void geo_plain() {
        NavRequest r = NavRequest.fromUri("geo:13.7563,100.5018");
        assertTrue(r.hasCoords);
        assertEquals(13.7563, r.lat, 1e-9);
        assertEquals(100.5018, r.lng, 1e-9);
        assertNull(r.name);
    }

    @Test public void geo_withTextLabel() {
        NavRequest r = NavRequest.fromUri("geo:13.7,100.5?q=%E0%B8%AA%E0%B8%A2%E0%B8%B2%E0%B8%A1");
        assertTrue(r.hasCoords);
        assertEquals(13.7, r.lat, 1e-9);
        assertEquals("สยาม", r.name);
    }

    @Test public void geo_zeroZeroWithCoordQueryAndLabel() {
        NavRequest r = NavRequest.fromUri("geo:0,0?q=13.7,100.5(My%20Shop)");
        assertTrue(r.hasCoords);
        assertEquals(13.7, r.lat, 1e-9);
        assertEquals(100.5, r.lng, 1e-9);
        assertEquals("My Shop", r.name);
    }

    @Test public void geo_zeroZeroWithTextIsQuery() {
        NavRequest r = NavRequest.fromUri("geo:0,0?q=Central+World");
        assertFalse(r.hasCoords);
        assertEquals("Central World", r.name);
    }

    @Test public void geo_withUncertaintyParam() {
        NavRequest r = NavRequest.fromUri("geo:13.7,100.5;u=35");
        assertEquals(13.7, r.lat, 1e-9);
        assertEquals(100.5, r.lng, 1e-9);
    }

    @Test public void googleNavigation_coords() {
        NavRequest r = NavRequest.fromUri("google.navigation:q=13.7563,100.5018");
        assertTrue(r.hasCoords);
        assertEquals(13.7563, r.lat, 1e-9);
        assertEquals(100.5018, r.lng, 1e-9);
    }

    @Test public void googleNavigation_withMode() {
        NavRequest r = NavRequest.fromUri("google.navigation:q=-33.85,151.21&mode=d");
        assertEquals(-33.85, r.lat, 1e-9);
        assertEquals(151.21, r.lng, 1e-9);
    }

    @Test public void googleNavigation_textIsQuery() {
        NavRequest r = NavRequest.fromUri("google.navigation:q=Siam%20Paragon");
        assertFalse(r.hasCoords);
        assertEquals("Siam Paragon", r.name);
    }

    @Test public void unknownOrEmpty() {
        assertNull(NavRequest.fromUri("https://example.com"));
        assertNull(NavRequest.fromUri("geo:0,0"));
        assertNull(NavRequest.fromUri("google.navigation:"));
        assertNull(NavRequest.fromUri(null));
    }
}
