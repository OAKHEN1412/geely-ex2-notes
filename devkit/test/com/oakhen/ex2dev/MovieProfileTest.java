package com.oakhen.ex2dev;

import com.oakhen.ex2dev.MovieProfile.Action;
import com.oakhen.ex2dev.MovieProfile.Fsm;
import com.oakhen.ex2dev.MovieProfile.Knob;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** MovieProfile tests: java MovieProfileTest  |  java MovieProfileTest dump DIR (writes sample enter.sh/exit.sh). */
public class MovieProfileTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }

    static final Knob F = new Knob("gov", MovieProfile.FILE, "/sys/class/devfreq/gpu/governor", "performance");
    static final Knob F2 = new Knob("missing", MovieProfile.FILE, "/sys/class/nothere/x", "1");
    static final Knob P = new Knob("prop1", MovieProfile.PROP, "sys.movie.test", "1");
    static final Knob P2 = new Knob("prop2", MovieProfile.PROP, "sys.movie.empty", "on");
    static final Knob S1 = new Knob("wsleep", MovieProfile.SETTING, "global:wifi_sleep_policy", "2");
    static final Knob S2 = new Knob("newset", MovieProfile.SETTING, "system:movie_new_key", "5");
    static final Knob[] SAMPLE = {F, F2, P, P2, S1, S2};

    static void bad(Knob k, String why) { check(MovieProfile.validate(k) != null, "reject " + why); }
    static Knob file(String t) { return new Knob("a", MovieProfile.FILE, t, "1"); }

    static void validation() {
        check(MovieProfile.validate(F) == null && MovieProfile.validate(P) == null && MovieProfile.validate(S1) == null, "valid sample knobs accepted");
        bad(file("/dev/null"), "/dev/null");
        bad(file("/dev/x"), "/dev/x");
        bad(file("/system/..") , "/system/..");
        bad(file("/sys/../dev/null"), "/sys/../dev/null");
        bad(file("/data/local/tmp/x"), "/data/...");
        bad(file("/vendor/x"), "/vendor/...");
        bad(file("/sys/a b"), "space in file path");
        bad(file("/sys/a'b"), "quote in file path");
        bad(new Knob("a", MovieProfile.PROP, "persist.x", "1"), "persist.x");
        bad(new Knob("a", MovieProfile.PROP, "ctl.restart", "1"), "ctl.restart");
        bad(new Knob("a", MovieProfile.PROP, "ro.x", "1"), "ro.x");
        bad(new Knob("a", MovieProfile.SETTING, "bogus:k", "1"), "bad setting ns");
        bad(new Knob("a", MovieProfile.SETTING, "global:k;rm", "1"), "bad setting key");
        bad(new Knob("a", MovieProfile.SETTING, "nocolon", "1"), "setting without ns");
        bad(new Knob("A-B", MovieProfile.PROP, "x.y", "1"), "bad id");
        for (String v : new String[]{"a;b", "a'b", "$(id)", "a`b`", "a|b", "a&b", "a>b", "a<b", "a\nb", "a\"b"})
            bad(new Knob("a", MovieProfile.PROP, "x.y", v), "value " + v.replace("\n", "\\n"));
        StringBuilder l = new StringBuilder(); for (int i = 0; i < 65; i++) l.append('a');
        bad(new Knob("a", MovieProfile.PROP, "x.y", l.toString()), "value > 64");
        check(MovieProfile.validate(new Knob("a", MovieProfile.PROP, "x.y", "a b:c,d+e-f_g.h")) == null, "value charset ok");
        check(MovieProfile.validateAll(new Knob[]{P, P}) != null, "duplicate id rejected");
        check(MovieProfile.validateAll(new Knob[]{P, new Knob("other", MovieProfile.PROP, "sys.movie.test", "2")}) != null, "duplicate target rejected");
        boolean threw = false;
        try { MovieProfile.enterScript(new Knob[]{file("/dev/null")}); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "enterScript throws on invalid knob");
        check(MovieProfile.KNOBS.length == 0, "KNOBS table starts empty");
        check(MovieProfile.anyVideo(java.util.Arrays.asList("com.google.android.apps.maps", "com.google.android.youtube")), "anyVideo: split YouTube|Maps = video");
        check(!MovieProfile.anyVideo(java.util.Arrays.asList("com.google.android.apps.maps", null)) && !MovieProfile.anyVideo(null), "anyVideo: no video / null");
    }

    static void scripts() {
        String en = MovieProfile.enterScript(SAMPLE), ex = MovieProfile.exitScript();
        check(en.indexOf('\'') < 0, "enterScript has no single quote");
        check(ex.indexOf('\'') < 0, "exitScript has no single quote");
        check(en.indexOf('\n') < 0 && ex.indexOf('\n') < 0, "scripts are single-line");
        check(!en.contains("/dev/") && !ex.contains("/dev/"), "scripts never mention /dev");
        check(en.endsWith("echo MOVIE_ON"), "enter ends MOVIE_ON");
        check(ex.contains("echo MOVIE_NOSTATE") && ex.endsWith("echo MOVIE_OFF; fi"), "exit has NOSTATE + OFF");
        check(en.contains("\"/sys/class/devfreq/gpu/governor\"") && en.contains("\"performance\""), "FILE target/value present");
        check(en.contains("setprop \"sys.movie.test\" \"1\"") && en.contains("getprop \"sys.movie.test\""), "PROP target/value present");
        check(en.contains("settings put global wifi_sleep_policy \"2\"") && en.contains("settings get global wifi_sleep_policy"), "SETTING target/value present");
        check(en.contains(MovieProfile.STATE), "enter uses STATE");
        check(ex.contains("/sys/*|/proc/*") && ex.contains("persist.*|ctl.*|ro.*") && ex.contains("settings delete"), "exit re-validates + deletes null settings");
        check(MovieProfile.enterScript(new Knob[0]).endsWith("echo MOVIE_ON"), "empty table still valid");
    }

    static void video() {
        check(MovieProfile.isVideo("org.smarttube.stable") && MovieProfile.isVideo("com.netflix.mediaclient")
                && MovieProfile.isVideo("com.google.android.youtube") && MovieProfile.isVideo("com.disney.disneyplus"), "video packages");
        check(!MovieProfile.isVideo(null) && !MovieProfile.isVideo("com.android.settings"), "non-video packages");
    }

    static void fsm() {
        Fsm f = new Fsm(false);
        long t = 0;
        check(f.tick(true, false, t += 3000) == Action.NONE && !f.active(), "1 video tick: no enter");
        check(f.tick(true, false, t += 3000) == Action.ENTER && f.active(), "2nd video tick: ENTER");
        check(f.tick(true, false, t += 3000) == Action.NONE, "no re-enter");
        check(f.tick(true, false, t += 3000) == Action.NONE, "no re-enter (again)");
        check(f.tick(false, false, t += 3000) == Action.NONE && f.active(), "leave 3s: no exit");
        check(f.tick(false, false, t += 3000) == Action.NONE && f.active(), "leave 6s: no exit");
        check(f.tick(false, false, t += 3000) == Action.NONE && f.active(), "leave 9s: no exit");
        check(f.tick(false, false, t += 3000) == Action.EXIT && !f.active(), "leave 12s: EXIT");
        check(f.tick(false, false, t += 3000) == Action.NONE, "EXIT only once");

        // flicker out < 10 s then back: no exit, no re-enter
        f = new Fsm(false); t = 0;
        f.tick(true, false, t += 3000); f.tick(true, false, t += 3000);
        check(f.tick(false, false, t += 3000) == Action.NONE, "flicker out");
        check(f.tick(false, false, t += 3000) == Action.NONE, "flicker out 2");
        check(f.tick(true, false, t += 3000) == Action.NONE && f.active(), "back in video: stays active, no ENTER");
        check(f.tick(false, false, t += 3000) == Action.NONE, "timer restarted after return (3s)");
        check(f.tick(false, false, t += 3000) == Action.NONE && f.active(), "timer restarted after return (6s)");

        // single video tick (app switch blip) never enters
        f = new Fsm(false); t = 0;
        f.tick(true, false, t += 3000); f.tick(false, false, t += 3000);
        check(f.tick(true, false, t += 3000) == Action.NONE && !f.active(), "non-consecutive video ticks do not enter");

        // CAM_RESUME once on leaving P while active
        f = new Fsm(false); t = 0;
        f.tick(true, true, t += 3000);
        check(f.tick(true, true, t += 3000) == Action.ENTER, "enter while parked");
        check(f.tick(true, true, t += 3000) == Action.NONE, "parked, still video");
        check(f.tick(true, false, t += 3000) == Action.CAM_RESUME, "left P: CAM_RESUME");
        check(f.tick(true, false, t += 3000) == Action.NONE, "CAM_RESUME only once");
        check(f.tick(true, false, t += 3000) == Action.NONE, "still not parked: none");
        check(f.tick(true, true, t += 3000) == Action.NONE, "back to P: none");
        check(f.tick(true, false, t += 3000) == Action.CAM_RESUME, "second leave P: CAM_RESUME again");
        f = new Fsm(false); t = 0;
        check(f.tick(false, true, t += 3000) == Action.NONE && f.tick(false, false, t += 3000) == Action.NONE, "no CAM_RESUME when inactive");

        // wasActive recovery
        f = new Fsm(true); t = 100000;
        check(f.active(), "recovered: active");
        check(f.tick(false, true, t) == Action.NONE, "recover tick 0: counts from first tick");
        check(f.tick(false, true, t += 3000) == Action.NONE && f.tick(false, true, t += 3000) == Action.NONE
                && f.tick(false, true, t += 3000) == Action.NONE, "recover 9s: none");
        check(f.tick(false, true, t += 3000) == Action.EXIT && !f.active(), "recover 12s: EXIT");
        f = new Fsm(true);
        check(f.tick(true, true, 5000) == Action.NONE && f.active(), "recovered + video still on: stays active, no ENTER");
        f = new Fsm(true);
        check(f.tick(false, false, 5000) == Action.CAM_RESUME, "recovered, not parked: CAM_RESUME (cam we may have paused)");
    }

    public static void main(String[] a) throws Exception {
        if (a.length == 2 && a[0].equals("dump")) {
            Files.write(Paths.get(a[1], "enter.sh"), MovieProfile.enterScript(SAMPLE).getBytes(StandardCharsets.UTF_8));
            Files.write(Paths.get(a[1], "exit.sh"), MovieProfile.exitScript().getBytes(StandardCharsets.UTF_8));
            return;
        }
        validation(); scripts(); video(); fsm();
        System.out.println(fail == 0 ? "ALL JAVA TESTS PASSED" : fail + " JAVA TEST(S) FAILED");
        if (fail != 0) System.exit(1);
    }
}
