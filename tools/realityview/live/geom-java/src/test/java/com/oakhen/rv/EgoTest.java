package com.oakhen.rv;

import static com.oakhen.rv.MiniJson.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EgoTest {
    @Test void egoPositionsMatchRv3Detections() throws Exception {
        Calib c = Fx.calib();
        Ego ego = new Ego(c);
        List<Object> cases = arr(obj(Fx.json("ego_cases.json")).get("cases"));
        double worst = 0; int objects = 0;
        for (Object co : cases) {
            Map<String, Object> cs = obj(co);
            List<Ego.Obj> all = new ArrayList<>();
            List<Object> perCam = arr(cs.get("boxes"));
            for (int ci = 0; ci < perCam.size(); ci++) {
                List<Ego.Box> boxes = new ArrayList<>();
                for (Object bo : arr(perCam.get(ci))) {
                    List<Object> b = arr(bo);
                    boxes.add(new Ego.Box(num(b.get(0)), num(b.get(1)), num(b.get(2)), num(b.get(3)), (String) b.get(4), num(b.get(5))));
                }
                all.addAll(ego.boxesToObjs(ci, boxes));
            }
            List<Ego.Obj> got = ego.merge(all);
            List<Object> exp = arr(cs.get("expected"));
            assertEquals(exp.size(), got.size(), "object count in " + cs.get("src"));
            for (int i = 0; i < exp.size(); i++) {
                Map<String, Object> e = obj(exp.get(i));
                Ego.Obj g = got.get(i);
                assertEquals(e.get("cls"), g.cls); assertEquals((int) num(e.get("cam")), g.cam); assertEquals(num(e.get("cross")), g.cross);
                worst = Math.max(worst, Math.max(Math.abs(num(e.get("x")) - g.x), Math.abs(num(e.get("y")) - g.y)));
                worst = Math.max(worst, Math.max(Math.abs(num(e.get("cx")) - g.cx), Math.abs(num(e.get("cy")) - g.cy)));
                objects++;
            }
        }
        System.out.printf("ego: %d cases, %d objects, worst position diff %.3e m%n", cases.size(), objects, worst);
        assertTrue(objects > 50);
        assertTrue(worst < 0.01, "within 1 cm");
    }


}
