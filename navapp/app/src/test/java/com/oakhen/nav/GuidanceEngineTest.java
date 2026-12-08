package com.oakhen.nav;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class GuidanceEngineTest {
    static final double LAT0 = 13.7000, LNG0 = 100.5000;
    static final double DLAT_PER_M = 1.0 / 111195.0;
    static final double DLNG_PER_M = 1.0 / (111195.0 * Math.cos(Math.toRadians(LAT0)));

    /** 1000 m north, then 1000 m east. Steps: depart, turn right (at the corner), arrive. */
    static Route lRoute() {
        double[] lat = {LAT0, LAT0 + 500 * DLAT_PER_M, LAT0 + 1000 * DLAT_PER_M, LAT0 + 1000 * DLAT_PER_M};
        double[] lng = {LNG0, LNG0, LNG0, LNG0 + 1000 * DLNG_PER_M};
        List<Route.Step> steps = new ArrayList<>();
        steps.add(new Route.Step("depart", "", 0, "ถนนสุขุมวิท", 1000, 100));
        steps.add(new Route.Step("turn", "right", 0, "ถนนพหลโยธิน", 1000, 100));
        steps.add(new Route.Step("arrive", "", 0, "", 0, 0));
        return new Route(lat, lng, steps, 200);
    }

    static double[] north(double m, double eastM) {
        return new double[]{LAT0 + m * DLAT_PER_M, LNG0 + eastM * DLNG_PER_M};
    }

    // ---- polyline / parsing ----
    @Test public void polylineRoundTrip() {
        double[] la = {13.7, 13.7123, 13.7456}, ln = {100.5, 100.5123, 100.4999};
        String enc = Geo.encodePolyline(la, ln, 6);
        double[][] d = Geo.decodePolyline(enc, 6);
        for (int i = 0; i < la.length; i++) {
            assertEquals(la[i], d[0][i], 1e-6);
            assertEquals(ln[i], d[1][i], 1e-6);
        }
    }

    @Test public void polylineKnownVector() { // Google's documented example, precision 5
        double[][] d = Geo.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5);
        assertEquals(38.5, d[0][0], 1e-5);
        assertEquals(-120.2, d[1][0], 1e-5);
        assertEquals(43.252, d[0][2], 1e-5);
        assertEquals(-126.453, d[1][2], 1e-5);
    }

    @Test public void parsesOsrmJson() throws Exception {
        Route fx = lRoute();
        String geom = Geo.encodePolyline(fx.lat, fx.lng, 6);
        String json = "{\"code\":\"Ok\",\"routes\":[{\"duration\":200.5,\"geometry\":\"" + geom.replace("\\", "\\\\") + "\",\"legs\":[{\"steps\":["
                + "{\"distance\":1000,\"duration\":100,\"name\":\"A\",\"maneuver\":{\"type\":\"depart\",\"modifier\":\"straight\"}},"
                + "{\"distance\":1000,\"duration\":100,\"name\":\"B\",\"maneuver\":{\"type\":\"turn\",\"modifier\":\"right\"}},"
                + "{\"distance\":0,\"duration\":0,\"name\":\"\",\"maneuver\":{\"type\":\"arrive\"}}]}]}]}";
        Route r = Route.fromOsrm(json);
        assertEquals(4, r.size());
        assertEquals(3, r.steps.size());
        assertEquals("turn", r.steps.get(1).type);
        assertEquals(1000, r.steps.get(1).startAlong, 5);
        assertEquals(2000, r.length, 15);
    }

    @Test(expected = org.json.JSONException.class)
    public void osrmErrorCodeThrows() throws Exception {
        Route.fromOsrm("{\"code\":\"NoRoute\",\"message\":\"x\"}");
    }

    // ---- snapping ----
    @Test public void snapsToRoute() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        double[] p = north(500, 10); // 10 m east of the north leg
        GuidanceEngine.State s = e.update(p[0], p[1], 10, 1000);
        assertEquals(500, s.progress, 3);
        assertEquals(10, s.offDistance, 1);
        assertFalse(s.offRoute);
        assertEquals(LNG0, s.snapLng, 1e-6);
    }

    @Test public void progressDoesNotGoBackwardsOnNoise() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        double[] a = north(600, 0), b = north(595, 0);
        e.update(a[0], a[1], 10, 1000);
        GuidanceEngine.State s = e.update(b[0], b[1], 10, 2000);
        assertEquals(600, s.progress, 3);
    }

    // ---- step advancement ----
    @Test public void stepAdvances() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        double[] p = north(900, 0);
        GuidanceEngine.State s = e.update(p[0], p[1], 10, 1000);
        assertEquals(1, s.nextStep);
        assertEquals("turn", s.next.type);
        assertEquals(100, s.distToManeuver, 3);
        assertEquals(1100, s.remaining, 5);

        p = north(1000, 300); // 300 m along the east leg
        s = e.update(p[0], p[1], 10, 2000);
        assertEquals(2, s.nextStep);
        assertEquals("arrive", s.next.type);
        assertEquals(700, s.distToManeuver, 5);
    }

    @Test public void remainingTimeShrinks() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        double[] p = north(500, 0);
        GuidanceEngine.State s = e.update(p[0], p[1], 10, 1000);
        assertEquals(150, s.remainingSec, 3);
    }

    // ---- off-route ----
    @Test public void offRouteNeedsEightSeconds() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        double[] p = north(300, 100); // 100 m east of the road
        GuidanceEngine.State s = e.update(p[0], p[1], 10, 20_000);
        assertTrue(s.offRoute);
        assertFalse(s.reroute);
        s = e.update(p[0], p[1], 10, 27_000);
        assertFalse(s.reroute);
        s = e.update(p[0], p[1], 10, 28_500);
        assertTrue(s.reroute);
    }

    @Test public void backOnRouteResetsTimer() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        double[] off = north(300, 100), on = north(320, 0);
        e.update(off[0], off[1], 10, 20_000);
        e.update(on[0], on[1], 10, 24_000);
        GuidanceEngine.State s = e.update(off[0], off[1], 10, 30_000);
        assertFalse(s.reroute); // timer restarted at 30 s
    }

    @Test public void rerouteRateLimited() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 25_000); // rerouted at t=25 s
        double[] p = north(300, 100);
        e.update(p[0], p[1], 10, 20_000);
        GuidanceEngine.State s = e.update(p[0], p[1], 10, 30_000); // off > 8 s but only 5 s since reroute
        assertTrue(s.offRoute);
        assertFalse(s.reroute);
        s = e.update(p[0], p[1], 10, 41_000);
        assertTrue(s.reroute);
        e.markRerouteRequested(41_000);
        s = e.update(p[0], p[1], 10, 50_000);
        assertFalse(s.reroute);
    }

    // ---- voice cues ----
    @Test public void cuesFireOncePerBand() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        List<String> said = new ArrayList<>();
        long t = 1000;
        for (double m = 0; m <= 1000; m += 10, t += 1000) {
            double[] p = north(m, 0);
            for (ThaiText.Cue c : e.update(p[0], p[1], 10, t).cues) said.add(ThaiText.speak(c));
        }
        assertEquals("เริ่มออกเดินทาง บน ถนนสุขุมวิท", said.get(0));
        assertTrue(said.toString(), said.contains("อีก 300 เมตร เลี้ยวขวา เข้าสู่ ถนนพหลโยธิน"));
        assertTrue(said.toString(), said.contains("อีก 50 เมตร เลี้ยวขวา เข้าสู่ ถนนพหลโยธิน"));
        assertTrue(said.toString(), said.contains("เลี้ยวขวา เข้าสู่ ถนนพหลโยธิน"));
        // no 700 m cue: speed 10 m/s and a 1000 m leg is not "highway"
        for (String s : said) assertFalse(s, s.startsWith("อีก 700"));
        // each band once
        int c300 = 0;
        for (String s : said) if (s.startsWith("อีก 300")) c300++;
        assertEquals(1, c300);
    }

    @Test public void highwayGets700Cue() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        List<String> said = new ArrayList<>();
        long t = 1000;
        for (double m = 0; m <= 1000; m += 20, t += 1000) {
            double[] p = north(m, 0);
            for (ThaiText.Cue c : e.update(p[0], p[1], 25, t).cues) said.add(ThaiText.speak(c));
        }
        boolean has700 = false;
        for (String s : said) if (s.startsWith("อีก 700") || s.startsWith("อีก 650") || s.startsWith("อีก 600")) has700 = true;
        assertTrue(said.toString(), has700);
    }

    @Test public void arrivalDetected() {
        GuidanceEngine e = new GuidanceEngine(lRoute(), 0);
        double[] p = north(1000, 500);
        e.update(p[0], p[1], 5, 1000);
        p = north(1000, 990);
        GuidanceEngine.State s = e.update(p[0], p[1], 5, 2000);
        assertTrue(s.arrived);
        boolean said = false;
        for (ThaiText.Cue c : s.cues) if (c.arrived) { said = true; assertEquals("ถึงจุดหมายแล้ว", ThaiText.speak(c)); }
        assertTrue(said);
        // not repeated
        assertTrue(e.update(p[0], p[1], 0, 3000).cues.isEmpty());
    }

    // ---- Thai strings ----
    @Test public void thaiInstructions() {
        assertEquals("เลี้ยวซ้าย", ThaiText.instruction("turn", "left", 0, ""));
        assertEquals("เลี้ยวขวา เข้าสู่ ถ.พหลโยธิน", ThaiText.instruction("turn", "right", 0, "ถ.พหลโยธิน"));
        assertEquals("เลี้ยวขวาเล็กน้อย", ThaiText.instruction("turn", "slight right", 0, ""));
        assertEquals("เลี้ยวซ้ายหักศอก", ThaiText.instruction("turn", "sharp left", 0, ""));
        assertEquals("กลับรถ", ThaiText.instruction("turn", "uturn", 0, ""));
        assertEquals("ตรงไป", ThaiText.instruction("continue", "straight", 0, ""));
        assertEquals("เข้าวงเวียน แล้วออกทางออกที่ 2 เข้าสู่ ถ.รัชดา", ThaiText.instruction("roundabout", "right", 2, "ถ.รัชดา"));
        assertEquals("ออกจากวงเวียน", ThaiText.instruction("exit roundabout", "right", 0, ""));
        assertEquals("ออกทางออกด้านขวา", ThaiText.instruction("off ramp", "right", 0, ""));
        assertEquals("ขึ้นทางขึ้นไปทางซ้าย เข้าสู่ ทางด่วน", ThaiText.instruction("on ramp", "left", 0, "ทางด่วน"));
        assertEquals("ตรงทางแยก ชิดขวา", ThaiText.instruction("fork", "right", 0, ""));
        assertEquals("สุดถนน เลี้ยวซ้าย", ThaiText.instruction("end of road", "left", 0, ""));
        assertEquals("ถึงจุดหมายแล้ว", ThaiText.instruction("arrive", "", 0, ""));
        assertEquals("ถึงจุดหมายแล้ว อยู่ทางซ้าย", ThaiText.instruction("arrive", "left", 0, ""));
    }

    @Test public void thaiDistances() {
        assertEquals("50 เมตร", ThaiText.distance(48));
        assertEquals("300 เมตร", ThaiText.distance(312));
        assertEquals("700 เมตร", ThaiText.distance(690));
        assertEquals("1.2 กิโลเมตร", ThaiText.distance(1210));
        assertEquals("2 กิโลเมตร", ThaiText.distance(2010));
    }

    @Test public void spokenWithDistance() {
        Route.Step s = new Route.Step("turn", "right", 0, "ถ.พหลโยธิน", 0, 0);
        assertEquals("อีก 300 เมตร เลี้ยวขวา เข้าสู่ ถ.พหลโยธิน", ThaiText.speak(new ThaiText.Cue(s, 300, false, false)));
        assertEquals("เลี้ยวขวา เข้าสู่ ถ.พหลโยธิน", ThaiText.speak(new ThaiText.Cue(s, 10, false, false)));
        assertEquals("Turn right onto X", ThaiText.englishInstruction(new Route.Step("turn", "right", 0, "X", 0, 0)));
    }
}
