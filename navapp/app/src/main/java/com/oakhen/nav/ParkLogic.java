package com.oakhen.nav;

import java.util.List;

/** Pure (no Android) helpers for the park-view panel: visibility rule, radar colours, metre-to-pixel scale. */
public final class ParkLogic {
    private ParkLogic() { }

    public static final int GEAR_R = 2, GEAR_P = 4, GEAR_D = 8, GEAR_N = 0;

    /** Gear codes P=4, D=8, N=0 are known-safe; R=2, null or anything else is treated as possibly reverse. */
    public static boolean gearKnownNotReverse(Integer gear) {
        return gear != null && (gear == GEAR_P || gear == GEAR_D || gear == GEAR_N);
    }
    public static final double MAX_SPEED_KMH = 8;
    public static final int SHOW_PDC_CM = 200;
    public static final double SHOW_OBJECT_M = 6;
    public static final int PDC_NONE = 511;
    public static final double RANGE_M = 8;

    public static final int GRAY = 0xFF8A919C;
    public static final int YELLOW = 0xFFFFD54F;
    public static final int ORANGE = 0xFFFF9800;
    public static final int RED = 0xFFE53935;

    /** A usable radar reading: non-null, 0..510 cm (511 = nothing). */
    public static boolean validPdc(Integer cm) {
        return cm != null && cm >= 0 && cm < PDC_NONE;
    }

    /** ARGB for a radar distance: >150 gray, 80-150 yellow, 40-80 orange, <40 red. */
    public static int colorForCm(int cm) {
        if (cm > 150) return GRAY;
        if (cm >= 80) return YELLOW;
        if (cm >= 40) return ORANGE;
        return RED;
    }

    /**
     * Park view is shown when: gear is KNOWN and not R (P/D/N; native reverse camera owns the screen), speed is unknown
     * or < 8 km/h, and (a radar reading < 200 cm OR some object within 6 m of the car).
     */
    public static boolean shouldShow(Integer gear, Double speedKmh, Integer pdcFront, Integer pdcRear,
                                     List<NearbyObject> objs) {
        if (!gearKnownNotReverse(gear)) return false;      // fail closed: unknown gear may be R (native camera owns the screen)
        if (speedKmh != null && speedKmh >= MAX_SPEED_KMH) return false;
        if (validPdc(pdcFront) && pdcFront < SHOW_PDC_CM) return true;
        if (validPdc(pdcRear) && pdcRear < SHOW_PDC_CM) return true;
        if (objs != null) {
            for (NearbyObject o : objs) if (Math.hypot(o.x, o.y) <= SHOW_OBJECT_M) return true;
        }
        return false;
    }

    /** Pixels per metre so that +-RANGE_M fits in a square of sizePx (minus a margin). */
    public static float pxPerMetre(float sizePx, float marginPx) {
        return Math.max(0f, (sizePx / 2f - marginPx) / (float) RANGE_M);
    }

    /** Clamp a coordinate in metres to the drawable range. */
    public static double clampM(double m) {
        return Math.max(-RANGE_M, Math.min(RANGE_M, m));
    }
}
