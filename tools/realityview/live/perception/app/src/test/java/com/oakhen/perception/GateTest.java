package com.oakhen.perception;

import static org.junit.Assert.*;

import java.util.Arrays;
import org.junit.Test;

public class GateTest {
    @Test public void unknownGearOrSpeedYields() {
        assertTrue(Gate.shouldYield(false, null, 8, false, true));
        assertTrue(Gate.shouldYield(true, null, 8, false, true));
        assertTrue(Gate.shouldYield(true, 50.0, null, false, true));
        assertTrue(Gate.shouldYield(true, 50.0, 7, false, true));
        assertTrue(Gate.shouldYield(true, Double.NaN, 8, false, true));
    }

    @Test public void reverse360AndScreenOffYield() {
        assertTrue(Gate.shouldYield(true, 50.0, 2, false, true));
        assertTrue(Gate.shouldYield(true, 50.0, 8, true, true));
        assertTrue(Gate.shouldYield(true, 50.0, 8, false, false));
    }

    @Test public void hysteresis() {
        assertTrue(Gate.shouldYield(false, 14.9, 8, false, true));
        assertFalse(Gate.shouldYield(false, 15.0, 8, false, true));
        assertFalse(Gate.shouldYield(true, 12.0, 8, false, true));
        assertTrue(Gate.shouldYield(true, 11.9, 4, false, true) );
        assertTrue(Gate.shouldYield(false, 13.0, 0, false, true));
        assertFalse(Gate.shouldYield(true, 13.0, 0, false, true));
    }

    @Test public void payloadLength() {
        TapProtocol.Header h = TapProtocol.parseHeader("{\"ts\":1,\"seq\":1,\"cam\":0,\"w\":1280,\"h\":800,\"fmt\":\"yuyv422\",\"state\":\"ok\",\"gear\":8,\"speed\":30,\"len\":2048000}");
        assertTrue(h.payloadMatches(1280, 800));
        assertFalse(h.payloadMatches(1280, 720));
        assertFalse(h.payloadMatches(640, 800));
        TapProtocol.Header e = TapProtocol.parseHeader("{\"ts\":1,\"state\":\"yield\",\"gear\":8,\"speed\":30,\"len\":0}");
        assertTrue(e.yielded()); assertFalse(e.hasFrame()); assertFalse(e.payloadMatches(1280, 800));
        assertEquals("GET -1 5", TapProtocol.request(TapProtocol.CAM_HEADER_ONLY, 5));
    }

    @Test public void uidTable() {
        String head = "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode";
        String cli = "   3: 0100007F:B8D2 0100007F:B8FB 01 00000000:00000000 00:00000000 00000000  1000        0 1234 1 0 0";
        String srv = "   4: 0100007F:B8FB 0100007F:B8D2 01 00000000:00000000 00:00000000 00000000 10150        0 1235 1 0 0";
        String wait = "   5: 0100007F:B8D3 0100007F:B8FB 06 00000000:00000000 00:00000000 00000000  2000        0 1 1 0 0";
        String v6 = "   6: 0000000000000000FFFF00000100007F:C001 0000000000000000FFFF00000100007F:B8FB 01 0:0 0:0 0  2000 0 1 1 0 0";
        assertEquals(1000, PeerUid.parse(Arrays.asList(head, srv, cli), 0xB8D2, 0xB8FB));
        assertEquals(-1, PeerUid.parse(Arrays.asList(head, wait), 0xB8D3, 0xB8FB));
        assertEquals(2000, PeerUid.parse(Arrays.asList(head, v6), 0xC001, 0xB8FB));
        assertEquals(-1, PeerUid.parse(Arrays.asList(head, "garbage", null), 1, 2));
        assertTrue(PeerUid.allowed(0) && PeerUid.allowed(1000) && PeerUid.allowed(2000));
        assertFalse(PeerUid.allowed(10150)); assertFalse(PeerUid.allowed(-1));
    }
}
