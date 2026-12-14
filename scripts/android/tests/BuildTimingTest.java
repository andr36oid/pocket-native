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
        // Owner pick 2026-12-14 "blend with the estimate": Regular Show said 1 min left at 11 % and took 13 more.
        long min = 60_000L;
        long early = BuildTiming.remaining(25 * min, 8_000, 11, 100);
        check("early in a build the learned estimate leads", 1, early >= 15 * min && early <= 25 * min ? 1 : 0);
        long late = BuildTiming.remaining(25 * min, 20 * min, 90, 100);
        check("late in a build the measured pace leads", 1, late >= 2 * min && late <= 3 * min + 30_000 ? 1 : 0);
        long over = BuildTiming.remaining(25 * min, 30 * min, 20, 100);
        check("past the estimate the measured pace leads", 1, over >= 100 * min ? 1 : 0);
        check("done means nothing left", 0, (int) BuildTiming.remaining(25 * min, 20 * min, 100, 100));
        long a = BuildTiming.remaining(25 * min, 4 * min, 4, 100), b = BuildTiming.remaining(25 * min, 4 * min + 1000, 6, 100);
        check("no jump when the first parts finish", 1, Math.abs(a - b) < 3 * min ? 1 : 0);
        // 2026-12-14 on the Ultra: The Trash Pack's page said "about 28 minutes" (measured, from Yasaburo's list)
        // over "12 min left" (this app's formula), and the learned times vanished: Yasaburo dismisses a finished
        // job, and the queue was the only place they were kept.
        check("a measured time from Yasaburo beats the formula", 28,
                BuildTiming.minutes("00040000000B0600", 19 * mb, new ArrayList<>(), 28));
        List<BuildTiming.Done> own = new ArrayList<>(Arrays.asList(new BuildTiming.Done("00040000000B0600", 19 * mb, 41)));
        check("this console's own time for the game beats the measured one", 41,
                BuildTiming.minutes("00040000000B0600", 19 * mb, own, 28));
        check("no measured time: as before", 2 * formula, BuildTiming.minutes("0004000000ABCD00", 640 * mb,
                new ArrayList<>(done.subList(0, 1)), 0));
        try {
            java.io.File file = java.io.File.createTempFile("history", ".tsv");
            file.delete();
            check("no history yet: empty", 0, BuildTiming.history(file).size());
            BuildTiming.remember(file, new BuildTiming.Done("0004000000111100", 320 * mb, 33));
            BuildTiming.remember(file, new BuildTiming.Done("0004000000ABCD00", 640 * mb, 97));
            List<BuildTiming.Done> kept = BuildTiming.history(file);
            check("finished builds are kept outside the queue", 2, kept.size());
            check("a dismissed build still teaches", 97, BuildTiming.minutes("0004000000ABCD00", 640 * mb, kept, 0));
            for (int i = 0; i < 30; i++) BuildTiming.remember(file, new BuildTiming.Done("00040000002" + i + "0000", mb, 5 + i));
            kept = BuildTiming.history(file);
            check("only the last 16 are kept", 16, kept.size());
            check("the newest is last", 34, (int) kept.get(kept.size() - 1).minutes);
            java.nio.file.Files.write(file.toPath(), "garbage line\n".getBytes(), java.nio.file.StandardOpenOption.APPEND);
            check("an unreadable line is skipped", 16, BuildTiming.history(file).size());
            file.delete();
        } catch (java.io.IOException e) {
            check("history file: " + e, 0, 1);
        }
        if (failed > 0) { System.out.println(failed + " FAILED"); System.exit(1); }
        System.out.println("ALL PASSED (BuildTiming)");
    }
}
