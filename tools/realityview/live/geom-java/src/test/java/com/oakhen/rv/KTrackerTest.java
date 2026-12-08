package com.oakhen.rv;

import static com.oakhen.rv.MiniJson.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KTrackerTest {
    static final double TOL = 1e-6;

    @Test void trackerStatesMatchPython() throws Exception {
        Calib c = Fx.calib();
        List<Object> cases = arr(obj(Fx.json("tracker_cases.json")).get("cases"));
        double worst = 0; int frames = 0, trackStates = 0;
        for (Object co : cases) {
            Map<String, Object> cs = obj(co);
            KTracker k = new KTracker(c);
            for (Object fo : arr(cs.get("frames"))) {
                Map<String, Object> f = obj(fo);
                List<KTracker.Det> dets = new ArrayList<>();
                for (Object d : arr(f.get("dets"))) { Map<String, Object> m = obj(d); dets.add(new KTracker.Det((String) m.get("cls"), num(m.get("conf")), num(m.get("x")), num(m.get("y")), num(m.get("cross")))); }
                List<KTracker.Track> out = k.update(dets);
                List<Object> exp = arr(f.get("tracks"));
                String where = cs.get("name") + " frame " + frames;
                assertEquals(exp.size(), k.tr.size(), "track count " + where);
                for (int i = 0; i < exp.size(); i++) {
                    Map<String, Object> e = obj(exp.get(i)); KTracker.Track t = k.tr.get(i);
                    assertEquals((int) num(e.get("id")), t.id, where); assertEquals(e.get("cls"), t.cls, where);
                    assertEquals((int) num(e.get("hits")), t.hits, where); assertEquals((int) num(e.get("miss")), t.miss, where); assertEquals((int) num(e.get("age")), t.age, where);
                    assertEquals(e.get("conf"), t.conf, where); assertEquals(e.get("is_cross"), t.isCross, where); assertEquals(e.get("hit_now"), t.hitNow, where);
                    List<Object> s = arr(e.get("s")), P = arr(e.get("P"));
                    for (int j = 0; j < 4; j++) worst = Math.max(worst, Math.abs(num(s.get(j)) - t.s[j]));
                    for (int j = 0; j < 16; j++) worst = Math.max(worst, Math.abs(num(P.get(j)) - t.P[j / 4][j % 4]));
                    worst = Math.max(worst, Math.abs(num(e.get("alpha")) - t.alpha)); worst = Math.max(worst, Math.abs(num(e.get("cross")) - t.cross));
                    if (e.get("hd") == null) assertNull(t.hd, where); else worst = Math.max(worst, Math.abs(num(e.get("hd")) - t.hd));
                    Map<String, Object> votes = obj(e.get("votes"));
                    assertEquals(votes.keySet(), t.votes.keySet(), where);
                    for (String key : votes.keySet()) worst = Math.max(worst, Math.abs(num(votes.get(key)) - t.votes.get(key)));
                    trackStates++;
                }
                List<Object> ids = arr(f.get("out_ids"));
                assertEquals(ids.size(), out.size(), "visible tracks " + where);
                for (int i = 0; i < ids.size(); i++) assertEquals((int) num(ids.get(i)), out.get(i).id, where);
                frames++;
            }
        }
        System.out.printf("tracker: %d frames, %d track-states compared, worst numeric diff %.3e%n", frames, trackStates, worst);
        assertTrue(trackStates > 100);
        assertTrue(worst < TOL, "worst " + worst);
    }

    @Test void newTrackNeedsThreeHitsAndLowConfIsIgnored() {
        KTracker k = new KTracker(3, 3, 0.35, 0.45, 32.0);
        List<KTracker.Det> low = List.of(new KTracker.Det("car", 0.4, 0, 8, 0));
        assertTrue(k.update(low).isEmpty()); assertEquals(0, k.tr.size());
        List<KTracker.Det> d = List.of(new KTracker.Det("car", 0.9, 0, 8, 0));
        assertTrue(k.update(d).isEmpty()); assertTrue(k.update(d).isEmpty());
        List<KTracker.Track> out = k.update(d);                         // third hit -> confirmed, alpha 0.34
        assertEquals(1, out.size()); assertEquals(0.34, out.get(0).alpha, 1e-12);
    }
}
