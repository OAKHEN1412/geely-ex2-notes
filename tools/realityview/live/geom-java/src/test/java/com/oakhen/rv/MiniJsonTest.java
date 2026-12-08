package com.oakhen.rv;

import static com.oakhen.rv.MiniJson.*;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class MiniJsonTest {
    @Test void parses() {
        Object o = parse("{\"a\":[1,2.5e-3,-4],\"b\":{\"c\":\"x\\u0041\\n\"},\"d\":null,\"e\":true}");
        assertEquals(2.5e-3, num(arr(obj(o).get("a")).get(1)), 0);
        assertEquals("xA\n", obj(obj(o).get("b")).get("c"));
        assertNull(obj(o).get("d")); assertEquals(Boolean.TRUE, obj(o).get("e"));
    }
}
