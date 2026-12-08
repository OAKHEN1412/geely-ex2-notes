package com.oakhen.perception;

/** Pure decision: may the GPU / camera be used right now? Unknown gear or speed = unsafe (fail closed). */
final class Gate {
    private Gate() {}

    static final double START_KMH = 15;   // start (or keep) running at or above this
    static final double STOP_KMH = 12;    // yield below this (hysteresis band 12..15 keeps the previous decision)

    static final int GEAR_P = 4, GEAR_R = 2, GEAR_N = 0, GEAR_D = 8;

    /** P / N / D only; null, R and any unrecognised code are not "known not reverse". */
    static boolean gearKnownNotReverse(Integer gear) {
        return gear != null && (gear == GEAR_P || gear == GEAR_N || gear == GEAR_D);
    }

    /** true = give the GPU and camera back (only radar/gear/speed are forwarded to navapp). */
    static boolean shouldYield(boolean wasRunning, Double speed, Integer gear, boolean avmShown, boolean screenOn) {
        if (!screenOn || avmShown || !gearKnownNotReverse(gear) || speed == null || Double.isNaN(speed)) return true;
        return wasRunning ? speed < STOP_KMH : speed < START_KMH;
    }
}
