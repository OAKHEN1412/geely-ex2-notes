package com.oakhen.nav;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.List;

public class LiveObjectFeedTest {
    @Test public void validFrame() {
        List<NearbyObject> l = LiveObjectFeed.parseLine(
                "{\"t\":1700000000000,\"objs\":[{\"id\":\"7\",\"cls\":\"car\",\"x\":-1.8,\"y\":12.4,\"h\":3.0},"
                + "{\"id\":\"9\",\"cls\":\"weird\",\"x\":2,\"y\":-5,\"h\":180}]}");
        assertNotNull(l);
        assertEquals(2, l.size());
        NearbyObject a = l.get(0);
        assertEquals("7", a.id);
        assertEquals("car", a.cls);
        assertEquals(-1.8, a.x, 1e-9);
        assertEquals(12.4, a.y, 1e-9);
        assertEquals(3.0, a.headingDeg, 1e-9);
        assertEquals(4.5, l.get(1).length(), 1e-9); // unknown class -> default size
    }

    @Test public void emptyFrameIsValid() {
        assertEquals(0, LiveObjectFeed.parseLine("{\"t\":1,\"objs\":[]}").size());
    }

    @Test public void malformedLinesReturnNull() {
        assertNull(LiveObjectFeed.parseLine(null));
        assertNull(LiveObjectFeed.parseLine(""));
        assertNull(LiveObjectFeed.parseLine("hello"));
        assertNull(LiveObjectFeed.parseLine("{\"t\":1,\"objs\":[{\"id\""));
        assertNull(LiveObjectFeed.parseLine("{\"t\":1}"));
        assertNull(LiveObjectFeed.parseLine("{\"t\":1,\"objs\":5}"));
        assertNull(LiveObjectFeed.parseLine("[1,2,3]"));
    }

    @Test public void missingFieldsHandled() {
        List<NearbyObject> l = LiveObjectFeed.parseLine(
                "{\"objs\":[{\"x\":1,\"y\":2},{\"id\":\"b\",\"cls\":\"bus\",\"y\":3},{\"id\":\"c\",\"x\":\"abc\",\"y\":1},"
                + "{\"id\":\"d\",\"cls\":null,\"x\":4,\"y\":5,\"h\":null},5,null]}");
        assertNotNull(l);
        assertEquals(2, l.size());            // only the ones with numeric x and y
        assertEquals("o0", l.get(0).id);      // missing id -> positional
        assertEquals("car", l.get(0).cls);    // missing cls -> car
        assertEquals(0, l.get(0).headingDeg, 0);
        assertEquals("d", l.get(1).id);
        assertEquals("car", l.get(1).cls);
        assertEquals(0, l.get(1).headingDeg, 0);
    }

    @Test public void capsObjectCount() {
        StringBuilder sb = new StringBuilder("{\"objs\":[");
        for (int i = 0; i < 200; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"id\":\"").append(i).append("\",\"x\":1,\"y\":").append(i).append('}');
        }
        sb.append("]}");
        List<NearbyObject> l = LiveObjectFeed.parseLine(sb.toString());
        assertEquals(LiveObjectFeed.MAX_OBJECTS, l.size());
        assertEquals("63", l.get(63).id); // first 64 kept
    }

    @Test public void extendedFields() {
        LiveObjectFeed.Frame f = LiveObjectFeed.parseFrame(
                "{\"objs\":[],\"pdc\":{\"front\":60,\"rear\":null},\"gear\":8,\"speed\":3.5}");
        assertNotNull(f);
        assertEquals(Integer.valueOf(60), f.pdcFront);
        assertNull(f.pdcRear);
        assertEquals(Integer.valueOf(8), f.gear);
        assertEquals(3.5, f.speedKmh, 1e-9);
    }

    @Test public void extendedFieldsAbsentOrBad() {
        LiveObjectFeed.Frame f = LiveObjectFeed.parseFrame("{\"objs\":[{\"x\":1,\"y\":2}]}");
        assertNull(f.pdcFront); assertNull(f.pdcRear); assertNull(f.gear); assertNull(f.speedKmh);
        assertEquals(1, f.objects.size());
        f = LiveObjectFeed.parseFrame("{\"objs\":[],\"pdc\":5,\"gear\":\"x\",\"speed\":null}");
        assertNotNull(f);
        assertNull(f.pdcFront); assertNull(f.gear); assertNull(f.speedKmh);
        f = LiveObjectFeed.parseFrame("{\"objs\":[],\"pdc\":{\"front\":511,\"rear\":120}}");
        assertEquals(Integer.valueOf(511), f.pdcFront); // kept; ParkLogic treats 511 as nothing
        assertEquals(Integer.valueOf(120), f.pdcRear);
    }

    @Test public void parseLineStillWorksWithExtras() {
        assertEquals(1, LiveObjectFeed.parseLine("{\"objs\":[{\"x\":1,\"y\":2}],\"gear\":2,\"pdc\":{\"front\":1}}").size());
        assertNull(LiveObjectFeed.parseFrame("{\"pdc\":{\"front\":1},\"gear\":8}")); // still needs objs
    }
}
