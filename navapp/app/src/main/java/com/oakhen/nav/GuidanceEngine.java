package com.oakhen.nav;

import java.util.ArrayList;
import java.util.List;

/**
 * Turn-by-turn guidance on a fixed {@link Route}: snaps GPS fixes, tracks the next maneuver,
 * produces voice cues and detects off-route. No Android dependencies.
 */
public final class GuidanceEngine {
    public static final double OFF_ROUTE_METERS = 40;
    public static final long OFF_ROUTE_MS = 8_000;
    public static final long REROUTE_MIN_GAP_MS = 15_000;
    public static final double ARRIVE_METERS = 25;
    /** Voice trigger distances, far to near (the last one means "now"). */
    static final double[] BANDS = {700, 300, 50, 15};

    public static final class State {
        public double snapLat, snapLng;
        public double progress;          // metres along the route
        public double offDistance;       // metres from the route
        public boolean offRoute;         // currently beyond OFF_ROUTE_METERS
        public boolean reroute;          // off for > 8 s and rate limit passed: caller should reroute now
        public boolean arrived;
        public int nextStep;             // index of the upcoming maneuver step
        public Route.Step next;
        public double distToManeuver;
        public double remaining;         // metres to destination
        public double remainingSec;
        public final List<ThaiText.Cue> cues = new ArrayList<>();
    }

    private final Route route;
    private int segHint = 0;
    private double progress = 0;
    private long offSince = -1;
    private long lastRerouteMs;
    private boolean arrived;
    private boolean startCueDone;
    private int cueStep = -1;
    private final boolean[] fired = new boolean[BANDS.length];

    public GuidanceEngine(Route route, long lastRerouteMs) {
        this.route = route;
        this.lastRerouteMs = lastRerouteMs;
    }

    /** Call when a reroute request is sent, to start the 15 s cool-down and reset the off-route timer. */
    public void markRerouteRequested(long nowMs) {
        lastRerouteMs = nowMs;
        offSince = -1;
    }

    public double progress() {
        return progress;
    }

    public Route route() {
        return route;
    }

    public State update(double lat, double lng, double speedMps, long nowMs) {
        State st = new State();
        snap(lat, lng, st);

        // ---- off-route ----
        st.offRoute = st.offDistance > OFF_ROUTE_METERS;
        if (st.offRoute) {
            if (offSince < 0) offSince = nowMs;
            if (nowMs - offSince > OFF_ROUTE_MS && nowMs - lastRerouteMs >= REROUTE_MIN_GAP_MS) st.reroute = true;
        } else {
            offSince = -1;
        }

        // ---- progress / next maneuver ----
        st.progress = progress;
        st.remaining = Math.max(0, route.length - progress);
        int n = route.steps.size();
        int next = Math.min(1, n - 1);
        while (next < n - 1 && route.steps.get(next).startAlong <= progress + 1) next++;
        st.nextStep = next;
        st.next = n == 0 ? null : route.steps.get(next);
        st.distToManeuver = st.next == null ? st.remaining : Math.max(0, st.next.startAlong - progress);
        st.remainingSec = remainingSeconds(progress);

        if (!arrived && !st.offRoute && st.remaining <= ARRIVE_METERS && progress > 0) {
            arrived = true;
            st.cues.add(new ThaiText.Cue(st.next, 0, true, false));
        }
        st.arrived = arrived;

        if (!arrived && st.next != null && !st.offRoute) emitCues(st, speedMps);
        return st;
    }

    // ---- internals ----
    private void snap(double lat, double lng, State st) {
        int n = route.size();
        if (n < 2) {
            st.snapLat = lat; st.snapLng = lng; st.offDistance = 0;
            return;
        }
        int lo = Math.max(0, segHint - 3);
        double bestD = Double.MAX_VALUE, bestT = 0;
        int best = -1;
        for (int i = lo; i < n - 1; i++) {
            if (best >= 0 && route.cum[i] > progress + 2000) break; // forward window
            double[] pr = Geo.project(lat, lng, route.lat[i], route.lng[i], route.lat[i + 1], route.lng[i + 1]);
            if (pr[1] < bestD) { bestD = pr[1]; bestT = pr[0]; best = i; }
        }
        boolean jumped = false;
        if (bestD > OFF_ROUTE_METERS) { // maybe we are on another part of the route: full scan
            for (int i = 0; i < n - 1; i++) {
                double[] pr = Geo.project(lat, lng, route.lat[i], route.lng[i], route.lat[i + 1], route.lng[i + 1]);
                if (pr[1] < bestD - 10) { bestD = pr[1]; bestT = pr[0]; best = i; jumped = true; }
            }
        }
        double along = route.cum[best] + bestT * (route.cum[best + 1] - route.cum[best]);
        if (jumped || along > progress) progress = along;    // never creep backwards on GPS noise
        segHint = jumped ? best : Math.max(segHint, best);
        double[] p = route.pointAt(progress);
        st.snapLat = p[0];
        st.snapLng = p[1];
        st.offDistance = bestD;
    }

    private double remainingSeconds(double prog) {
        double sec = 0;
        int n = route.steps.size();
        for (int i = 0; i < n; i++) {
            Route.Step s = route.steps.get(i);
            double end = i + 1 < n ? route.steps.get(i + 1).startAlong : route.length;
            if (end <= prog) continue;
            double span = Math.max(1e-6, end - s.startAlong);
            double left = end - Math.max(prog, s.startAlong);
            sec += s.duration * Math.min(1, left / span);
        }
        return sec;
    }

    private void emitCues(State st, double speedMps) {
        if (!startCueDone) {
            startCueDone = true;
            if (!route.steps.isEmpty()) st.cues.add(new ThaiText.Cue(route.steps.get(0), 0, false, true));
        }
        if (cueStep != st.nextStep) { // new maneuver: reset the bands
            cueStep = st.nextStep;
            java.util.Arrays.fill(fired, false);
        }
        double d = st.distToManeuver;
        double prevLen = st.next.startAlong - route.steps.get(Math.max(0, st.nextStep - 1)).startAlong;
        boolean any = false;
        for (int b = 0; b < BANDS.length; b++) {
            if (fired[b] || d > BANDS[b]) continue;
            fired[b] = true;
            if (b == 0 && !(prevLen >= 900 && speedMps >= 15)) continue; // 700 m only on fast, long stretches
            any = true;
        }
        if (any) st.cues.add(new ThaiText.Cue(st.next, d, false, false));
    }
}
