package com.oakhen.nav;

import java.util.ArrayList;
import java.util.List;

/** Debug-only: three fake cars orbiting the ego at different radii/speeds. Pure function of time. */
public final class FakeVehicleSource {
    public List<NearbyObject> at(long timeMs) {
        double t = timeMs / 1000.0;
        List<NearbyObject> out = new ArrayList<>();
        String[] cls = {"car", "truck", "motorcycle"};
        double[] radius = {16, 26, 21};
        double[] w = {0.35, -0.22, 0.5}; // rad/s
        for (int i = 0; i < 3; i++) {
            double a = w[i] * t + i * 2.1;
            double x = radius[i] * Math.sin(a), y = radius[i] * Math.cos(a);
            // tangent direction of travel (relative to ego), degrees clockwise from ego forward
            double dir = Math.toDegrees(Math.atan2(Math.cos(a) * Math.signum(w[i]), -Math.sin(a) * Math.signum(w[i])));
            out.add(new NearbyObject("fake" + i, cls[i], x, y, (dir + 360) % 360));
        }
        return out;
    }
}
