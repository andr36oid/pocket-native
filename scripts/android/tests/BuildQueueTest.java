package io.github.pocketnative;

import java.util.Arrays;
import java.util.List;

public final class BuildQueueTest {
    public static void main(String[] args) {
        List<String> jobs = Arrays.asList("complete", "failed", "cancelled", "queued", "queued");
        check(BuildQueuePolicy.next(jobs, false, 20) == 3, "queued games run in insertion order");
        check(BuildQueuePolicy.next(jobs, false, 19) == -1, "pause below 20 percent");
        check(BuildQueuePolicy.next(jobs, true, 10) == 3, "charging permits building");
        check(BuildQueuePolicy.next(jobs, false, -1) == 3, "unknown battery reading does not block");
        check(BuildQueuePolicy.next(Arrays.asList("building", "queued"), true, 100) == 0,
                "interrupted build resumes before the next game");
        check(BuildQueuePolicy.next(Arrays.asList("paused", "queued"), true, 50) == -1,
                "manual pause holds the queue even when charging");
        check(BuildQueuePolicy.next(Arrays.asList("waiting_for_charge", "queued"), false, 22) == -1,
                "battery pause waits for a charger");
        check(BuildQueuePolicy.next(Arrays.asList("waiting_for_charge", "queued"), true, 12) == 0,
                "charger resumes the battery-paused game");
        check(BuildQueuePolicy.next(Arrays.asList("cancelled", "queued"), true, 80) == 1,
                "cancel allows the next game");
        check(BuildQueuePolicy.percent("queued", 0, 0) == 0, "queued progress");
        check(BuildQueuePolicy.percent("building", 37, 100) == 37, "weighted progress");
        check(BuildQueuePolicy.percent("building", 100, 100) == 99, "link and import are unfinished");
        check(BuildQueuePolicy.percent("complete", 0, 0) == 100, "published result");

        check(TitleSettings.validCap(0) && TitleSettings.validCap(20) &&
                TitleSettings.validCap(30) && TitleSettings.validCap(60), "supported frame caps");
        check(!TitleSettings.validCap(45), "unsupported frame cap");
        check(TitleSettings.validLayout("swapped") && TitleSettings.validLayout("bottom_only") &&
                TitleSettings.validLayout("auto") && !TitleSettings.validLayout("other"), "supported screen layouts");
        check(TitleSettings.defaultCap("0004000000054000") == 60, "SM3DL held full speed at 60");
        check(TitleSettings.defaultCap("0004000000033600") == 60, "OoT held full speed at 60");
        check(TitleSettings.defaultCap("0004000000030800") == 60, "Mario Kart 7 held full speed at 60");
        check(TitleSettings.defaultCap("0004000000055D00") == 60, "Pokémon X held full speed at 60");
        check(TitleSettings.defaultCap("000400000010BF00") == 60, "Kirby held full speed at 60");
        check(TitleSettings.defaultCap("00040000000EC300") == 60, "A Link Between Worlds held full speed at 60");
        check(TitleSettings.defaultCap("0004000000086300") == 30, "Animal Crossing fell below full speed at 60");
        check(TitleSettings.defaultCap("0004000000000000") == 30, "unmeasured default");
    }

    private static void check(boolean passed, String label) {
        if (!passed) throw new AssertionError(label);
    }
}
