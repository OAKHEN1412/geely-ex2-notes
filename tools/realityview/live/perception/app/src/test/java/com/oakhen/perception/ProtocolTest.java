package com.oakhen.perception;

import static org.junit.Assert.*;

import com.oakhen.rv.MiniJson;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class ProtocolTest {
    @Test public void helloAndRequestLines() {
        assertEquals("EX2LIVE 1 abc123", TapProtocol.hello(" abc123\n"));
        assertEquals("EX2LIVE 1 -", TapProtocol.hello(null));
        assertEquals("EX2LIVE 1 -", TapProtocol.hello("two words"));
        assertEquals("GET 0 1733650000123", TapProtocol.request(0, 1733650000123L));
        assertEquals("GET 2 0", TapProtocol.request(2, -5));
    }

    @Test public void parsesHello() {
        TapProtocol.Hello ok = TapProtocol.parseHello("{\"ok\":true,\"proto\":1,\"auth\":\"uid\",\"w\":1280,\"h\":800,\"fmt\":\"yuyv422\",\"cams\":[\"front\",\"rear\",\"left\",\"right\"]}");
        assertTrue(ok.ok); assertEquals("uid", ok.auth);
        TapProtocol.Hello no = TapProtocol.parseHello("{\"ok\":false,\"error\":\"auth\"}");
        assertFalse(no.ok); assertEquals("auth", no.error);
        assertFalse(TapProtocol.parseHello("garbage").ok);
    }

    /** exactly what LiveTap.respond() writes (org.json: null -> JSONObject.NULL -> null) */
    @Test public void parsesFrameHeader() {
        TapProtocol.Header h = TapProtocol.parseHeader("{\"ts\":1733650000123,\"seq\":42,\"cam\":0,\"w\":1280,\"h\":800,\"fmt\":\"yuyv422\",\"state\":\"ok\",\"gear\":8,\"speed\":23.4,\"pdc\":{\"front\":511,\"rear\":null},\"len\":2048000}");
        assertEquals(1733650000123L, h.ts); assertEquals(42, h.seq); assertEquals(2048000, h.len);
        assertTrue(h.hasFrame()); assertFalse(h.reverse());
        assertEquals(Integer.valueOf(8), h.gear); assertEquals(23.4, h.speed, 1e-9);
        assertEquals(Integer.valueOf(511), h.pdcFront); assertNull(h.pdcRear);
    }

    @Test public void reverseAndEmptyStates() {
        TapProtocol.Header r = TapProtocol.parseHeader("{\"ts\":0,\"seq\":7,\"cam\":0,\"w\":1280,\"h\":800,\"fmt\":\"yuyv422\",\"state\":\"reverse\",\"gear\":2,\"speed\":null,\"pdc\":{\"front\":null,\"rear\":45},\"len\":0}");
        assertFalse(r.hasFrame()); assertTrue(r.reverse()); assertNull(r.speed); assertEquals(Integer.valueOf(45), r.pdcRear);
        TapProtocol.Header g = TapProtocol.parseHeader("{\"state\":\"ok\",\"gear\":2,\"len\":0}");   // gear R wins even if a stale "ok" slipped through
        assertTrue(g.reverse());
        TapProtocol.Header n = TapProtocol.parseHeader("{\"state\":\"cam_off\",\"gear\":null,\"len\":0}");
        assertFalse(n.hasFrame()); assertFalse(n.reverse()); assertNull(n.gear);
    }

    @Test public void rejectsBadHeaders() {
        for (String bad : Arrays.asList("", "nope", "[1,2]", "{\"state\":\"ok\",\"len\":-1}",
                "{\"state\":\"ok\",\"fmt\":\"yuyv422\",\"w\":1280,\"h\":800,\"len\":5}", "{\"state\":\"ok\",\"fmt\":\"nv12\",\"w\":1280,\"h\":800,\"len\":2048000}")) {
            try { TapProtocol.parseHeader(bad); fail("accepted: " + bad); } catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void ndjsonFrameMatchesNavappContract() {
        String line = FeedCodec.frame(1733650000123L, Arrays.asList(
                new FeedCodec.Obj("7", "car", -1.8, 12.4, 0.0),
                new FeedCodec.Obj("12", "truck", 3.456, 20.0, 90.0),
                new FeedCodec.Obj("x\"y", "person", -0.0, 5.004, -0.0)), 511, null, 8, 23.45);
        assertFalse(line.contains("\n"));
        assertEquals("{\"t\":1733650000123,\"objs\":[{\"id\":\"7\",\"cls\":\"car\",\"x\":-1.8,\"y\":12.4,\"h\":0},"
                + "{\"id\":\"12\",\"cls\":\"truck\",\"x\":3.46,\"y\":20,\"h\":90},{\"id\":\"x\\\"y\",\"cls\":\"person\",\"x\":0,\"y\":5,\"h\":0}],"
                + "\"pdc\":{\"front\":511,\"rear\":null},\"gear\":8,\"speed\":23.5}", line);
        // and it parses back to the same values (navapp uses org.json; MiniJson stands in here)
        Map<String, Object> m = MiniJson.obj(MiniJson.parse(line));
        List<Object> objs = MiniJson.arr(m.get("objs"));
        assertEquals(3, objs.size());
        assertEquals(-1.8, MiniJson.num(MiniJson.obj(objs.get(0)).get("x")), 0);
        assertEquals("x\"y", MiniJson.obj(objs.get(2)).get("id"));
        assertNull(MiniJson.obj(m.get("pdc")).get("rear"));
        assertEquals(8.0, MiniJson.num(m.get("gear")), 0);
    }

    @Test public void emptyFrameKeepsVehicleFields() {
        assertEquals("{\"t\":5,\"objs\":[],\"pdc\":{\"front\":null,\"rear\":null},\"gear\":null,\"speed\":null}",
                FeedCodec.frame(5, Collections.<FeedCodec.Obj>emptyList(), null, null, null, null));
        assertEquals("{\"t\":5,\"objs\":[],\"pdc\":{\"front\":120,\"rear\":33},\"gear\":2,\"speed\":0}",
                FeedCodec.frame(5, Collections.<FeedCodec.Obj>emptyList(), 120, 33, 2, 0.0));
    }

    @Test public void numberFormatting() {
        assertEquals("0", FeedCodec.num(Double.NaN, 2));
        assertEquals("12.4", FeedCodec.num(12.4, 2));
        assertEquals("-3", FeedCodec.num(-3.001, 2));
        assertEquals("180", FeedCodec.num(179.9, 0));
    }
}
