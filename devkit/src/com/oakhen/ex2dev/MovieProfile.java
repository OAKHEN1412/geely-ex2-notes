package com.oakhen.ex2dev;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * "Movie profile": a table of system knobs applied while a video app is in front and restored in full afterwards.
 * Pure Java (no android.*) so it can be unit-tested on the PC: devkit/test/run_movie_test.sh.
 *
 * Safety design:
 *  - every knob is validated (whitelisted path prefixes / key charsets / value charset) before a script is generated;
 *  - scripts contain NO single quote (RootAdb wraps the whole command in '...'), no newline, no /dev redirect;
 *  - the original value is appended to STATE *before* the new value is written, and never overwritten while a line
 *    for that id exists (so a double ENTER, or an ENTER after an app kill, cannot lose the true original);
 *  - exitScript restores purely from STATE (independent of the current KNOBS table) and re-validates what it reads.
 */
final class MovieProfile {
    private MovieProfile() {}

    static final int FILE = 0, PROP = 1, SETTING = 2;

    static final class Knob {
        final String id; final int kind; final String target; final String value;
        Knob(String id, int kind, String target, String value) {
            this.id = id; this.kind = kind; this.target = target; this.value = value;
        }
    }

    /** Real table. EMPTY on purpose: the supervisor fills it after measuring on the car. */
    static final Knob[] KNOBS = {};

    static final String STATE = "/data/local/tmp/ex2movie.state";

    static final String[] VIDEO = {"com.netflix.mediaclient", "com.disney.disneyplus", "com.google.android.youtube",
            "org.smarttube.stable"};

    static boolean isVideo(String pkg) {
        if (pkg == null) return false;
        for (String v : VIDEO) if (v.equals(pkg)) return true;
        return false;
    }

    /** true if any package in the list is a video app (e.g. all visible tasks, so a YouTube|Maps split still counts). */
    static boolean anyVideo(Iterable<String> pkgs) {
        if (pkgs == null) return false;
        for (String p : pkgs) if (isVideo(p)) return true;
        return false;
    }

    // ---------------- validation ----------------

    private static final Pattern ID = Pattern.compile("[a-z0-9_]+");
    private static final Pattern FILE_CH = Pattern.compile("[A-Za-z0-9_./-]+");
    private static final Pattern PROP_CH = Pattern.compile("[A-Za-z0-9_.-]+");
    private static final Pattern KEY_CH = Pattern.compile("[A-Za-z0-9_.]+");
    private static final Pattern VAL_CH = Pattern.compile("[A-Za-z0-9_.:,+ -]*");

    static String validate(Knob k) {
        if (k == null) return "null knob";
        if (k.id == null || !ID.matcher(k.id).matches()) return "bad id";
        if (k.target == null) return "null target";
        if (k.value == null || !VAL_CH.matcher(k.value).matches()) return "bad value charset";
        if (k.value.length() > 64) return "value too long";
        switch (k.kind) {
            case FILE:
                if (!FILE_CH.matcher(k.target).matches()) return "bad file charset";
                if (k.target.contains("..")) return "path traversal";
                if (!(k.target.startsWith("/sys/") || k.target.startsWith("/proc/"))) return "file must be under /sys/ or /proc/";
                return null;
            case PROP:
                if (!PROP_CH.matcher(k.target).matches()) return "bad prop charset";
                if (k.target.startsWith("persist.")) return "persist.* not allowed";
                if (k.target.startsWith("ctl.")) return "ctl.* not allowed";
                if (k.target.startsWith("ro.")) return "ro.* not allowed";
                return null;
            case SETTING: {
                int c = k.target.indexOf(':');
                if (c < 0) return "setting needs ns:key";
                String ns = k.target.substring(0, c), key = k.target.substring(c + 1);
                if (!(ns.equals("system") || ns.equals("global") || ns.equals("secure"))) return "bad setting namespace";
                if (!KEY_CH.matcher(key).matches()) return "bad setting key";
                return null;
            }
            default:
                return "bad kind";
        }
    }

    /** Validates each knob plus uniqueness of ids and of (kind,target) (so restore order cannot matter). */
    static String validateAll(Knob[] ks) {
        Set<String> ids = new HashSet<String>(), targets = new HashSet<String>();
        for (Knob k : ks) {
            String e = validate(k);
            if (e != null) return (k == null ? "?" : k.id) + ": " + e;
            if (!ids.add(k.id)) return k.id + ": duplicate id";
            if (!targets.add(k.kind + "|" + k.target)) return k.id + ": duplicate target";
        }
        return null;
    }

    // ---------------- scripts (POSIX sh: mksh/toybox + bash; one line; no single quote) ----------------

    /** Shared prelude: S=state file, TB=tab, has ID = state already holds a line for ID. */
    private static String prelude() {
        return "S=\"" + STATE + "\"; TB=$(printf \"\\t\"); "
             + "has() { [ -f \"$S\" ] || return 1; while IFS=\"$TB\" read -r a b; do [ \"$a\" = \"$1\" ] && return 0; done < \"$S\"; return 1; }; ";
    }

    private static final String REC = "printf \"%s\\t%s\\t%s\\t%s\\n\"";

    static String enterScript(Knob[] ks) {
        String err = validateAll(ks);
        if (err != null) throw new IllegalArgumentException(err);
        StringBuilder b = new StringBuilder(prelude());
        for (Knob k : ks) {
            switch (k.kind) {
                case FILE:
                    b.append("if [ -w \"").append(k.target).append("\" ]; then ")
                     .append("if ! has ").append(k.id).append("; then IFS= read -r o < \"").append(k.target).append("\"; ")
                     .append(REC).append(" ").append(k.id).append(" FILE \"").append(k.target).append("\" \"$o\" >> \"$S\"; fi; ")
                     .append("printf \"%s\\n\" \"").append(k.value).append("\" > \"").append(k.target).append("\" || echo \"SKIP ").append(k.id).append("\"; ")
                     .append("else echo \"SKIP ").append(k.id).append("\"; fi; ");
                    break;
                case PROP:
                    b.append("if ! has ").append(k.id).append("; then o=$(getprop \"").append(k.target).append("\"); ")
                     .append(REC).append(" ").append(k.id).append(" PROP \"").append(k.target).append("\" \"$o\" >> \"$S\"; fi; ")
                     .append("setprop \"").append(k.target).append("\" \"").append(k.value).append("\"; ");
                    break;
                default: {
                    int c = k.target.indexOf(':');
                    String ns = k.target.substring(0, c), key = k.target.substring(c + 1);
                    b.append("if ! has ").append(k.id).append("; then o=$(settings get ").append(ns).append(" ").append(key).append("); ")
                     .append(REC).append(" ").append(k.id).append(" SETTING \"").append(k.target).append("\" \"$o\" >> \"$S\"; fi; ")
                     .append("settings put ").append(ns).append(" ").append(key).append(" \"").append(k.value).append("\"; ");
                }
            }
        }
        b.append("echo MOVIE_ON");
        return b.toString();
    }

    /**
     * Restores everything recorded in STATE (file order; knobs have unique ids and targets so order is irrelevant),
     * then deletes STATE. Re-validates the targets read from the file.
     */
    static String exitScript() {
        return prelude()
            + "if [ ! -f \"$S\" ]; then echo MOVIE_NOSTATE; else "
            + "while IFS=\"$TB\" read -r i k t o; do case \"$k\" in "
            + "FILE) case \"$t\" in /sys/*|/proc/*) case \"$t\" in *..*) ;; *) [ -n \"$o\" ] && [ -w \"$t\" ] && printf \"%s\\n\" \"$o\" > \"$t\";; esac;; esac;; "
            + "PROP) case \"$t\" in persist.*|ctl.*|ro.*|\"\") ;; *) setprop \"$t\" \"$o\";; esac;; "
            + "SETTING) ns=${t%%:*}; key=${t#*:}; case \"$ns\" in system|global|secure) "
            + "if [ \"$o\" = null ]; then settings delete \"$ns\" \"$key\"; else settings put \"$ns\" \"$key\" \"$o\"; fi;; esac;; "
            + "esac; done < \"$S\"; rm -f \"$S\"; echo MOVIE_OFF; fi";
    }

    // ---------------- state machine ----------------

    enum Action { NONE, ENTER, EXIT, CAM_RESUME }

    static final class Fsm {
        static final int ENTER_TICKS = 2;
        static final long EXIT_AFTER_MS = 10_000;

        private boolean active;
        private int streak;
        private long lastVideo = -1;
        private boolean prevParked;

        /** wasActive = profile was applied before an app kill: recover and exit by the normal timing. */
        Fsm(boolean wasActive) {
            this.active = wasActive;
            this.prevParked = wasActive;   // so a first tick with parked=false resumes a camera we may have paused
        }

        boolean active() { return active; }

        Action tick(boolean videoFg, boolean parked, long nowMs) {
            boolean wasParked = prevParked;
            prevParked = parked;
            if (videoFg) {
                streak++;
                lastVideo = nowMs;
                if (!active && streak >= ENTER_TICKS) { active = true; return Action.ENTER; }
            } else {
                streak = 0;
                if (active) {
                    if (lastVideo < 0) lastVideo = nowMs;
                    if (nowMs - lastVideo >= EXIT_AFTER_MS) { active = false; lastVideo = -1; return Action.EXIT; }
                }
            }
            if (active && wasParked && !parked) return Action.CAM_RESUME;
            return Action.NONE;
        }
    }
}
