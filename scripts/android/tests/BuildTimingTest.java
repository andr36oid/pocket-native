package io.github.pocketnative;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Build time learning (owner pick 2026-12-13): estimates follow how long builds took on this console. */
public final class BuildTimingTest {
    private static int failed;

    private static void check(String name, int want, int got) {
        boolean ok = want == got;
        System.out.println((ok ? "ok    " : "FAIL  ") + name + (ok ? "" : ": want " + want + " got " + got));
        if (!ok) failed++;
    }

    public static void main(String[] args) {
        long mb = 1024L * 1024;
        int formula = BuildTiming.minutes("0004000000ABCD00", 640 * mb);
        check("nothing built yet: the formula", formula, BuildTiming.minutes("0004000000ABCD00", 640 * mb, new ArrayList<>()));
        List<BuildTiming.Done> done = new ArrayList<>(Arrays.asList(
                new BuildTiming.Done("0004000000111100", 320 * mb, 2 * BuildTiming.minutes("0004000000111100", 320 * mb))));
        check("one build took twice the estimate: twice", 2 * formula, BuildTiming.minutes("0004000000ABCD00", 640 * mb, done));
        done.add(new BuildTiming.Done("0004000000ABCD00", 640 * mb, 97));
        check("the same game again: its real time", 97, BuildTiming.minutes("0004000000ABCD00", 640 * mb, done));
        check("title case does not matter", 97, BuildTiming.minutes("0004000000abcd00", 640 * mb, done));
        List<BuildTiming.Done> mixed = new ArrayList<>();
        for (double r : new double[] {0.5, 1.0, 1.5, 9.0, 1.2}) {
            String t = "00040000001" + mixed.size() + "0000";
            mixed.add(new BuildTiming.Done(t, 320 * mb, (long) Math.round(r * BuildTiming.minutes(t, 320 * mb))));
        }
        int median = (int) Math.round(formula * 1.2);
        check("the median ratio, one odd build does not throw it", median, BuildTiming.minutes("0004000000ABCD00", 640 * mb, mixed));
        List<BuildTiming.Done> zero = new ArrayList<>(Arrays.asList(new BuildTiming.Done("0004000000222200", 50 * mb, 0)));
        check("a build without a time is skipped", formula, BuildTiming.minutes("0004000000ABCD00", 640 * mb, zero));
        if (failed > 0) { System.out.println(failed + " FAILED"); System.exit(1); }
        System.out.println("ALL PASSED (BuildTiming)");
    }
}
