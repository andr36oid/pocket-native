package io.github.pocketnative;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Owner ruling 2026-12-14: a game pauses a running build while it plays; 2 GB consoles freeze the build
 *  in memory, 1 GB consoles stop it with its finished files kept; back at Home only those builds go on. */
public final class PlayPauseTest {
    public static void main(String[] args) {
        check(PlayPause.freezes(2L << 30), "a 2 GB console freezes the build");
        check(PlayPause.freezes(1900L << 20), "about 1.9 GB reported free of the kernel still counts as 2 GB");
        check(!PlayPause.freezes(1L << 30), "a 1 GB console stops the build to disk");
        check(!PlayPause.freezes(980L << 20), "about 1 GB as reported stops to disk");

        check(PlayPause.parentOf("123 (3dsrecomp) S 45 123 123 0") == 45, "parent from /proc stat");
        check(PlayPause.parentOf("77 (cc (1) x) R 76 1 1") == 76, "name with brackets and spaces");
        check(PlayPause.parentOf("garbage") == -1, "unreadable stat");
        Map<Integer, Integer> parents = new HashMap<>();
        parents.put(10, 1); parents.put(11, 10); parents.put(12, 11); parents.put(13, 1); parents.put(14, 12);
        check(PlayPause.tree(parents, 10).equals(Arrays.asList(10, 11, 12, 14)), "the build and everything under it, parent first");

        // a building job on a 2 GB console: frozen in place, it stays the active build
        FakeFreezer freezer = new FakeFreezer();
        BuildJob running = job("a", "building");
        BuildJob waiting = job("b", "queued");
        BuildJob mine = job("c", "paused");
        List<BuildJob> jobs = new ArrayList<>(Arrays.asList(running, waiting, mine));
        check(PlayPause.pause(jobs, "a", true, freezer), "pausing for play changes the queue");
        check(freezer.frozen.contains("a"), "the running build is frozen");
        check("paused".equals(running.status) && running.playPaused && running.frozen, "running build shows paused, frozen for play");
        check(PlayPause.MESSAGE.equals(running.message), "it says why");
        check("paused".equals(waiting.status) && waiting.playPaused && !waiting.frozen, "a queued build waits too");
        check("paused".equals(mine.status) && !mine.playPaused, "a build the user paused is not marked");

        check(PlayPause.resume(jobs, freezer), "back at Home changes the queue");
        check(freezer.thawed.contains("a"), "the frozen build goes on");
        check("building".equals(running.status) && !running.playPaused && !running.frozen && running.message.isEmpty(), "frozen build is building again");
        check("queued".equals(waiting.status) && !waiting.playPaused, "the queued build is queued again");
        check("paused".equals(mine.status), "the user's own pause stays");
        check(!PlayPause.resume(jobs, freezer), "a second return to Home changes nothing");

        // a 1 GB console: the running build is asked to stop with its files kept
        BuildJob small = job("d", "building");
        List<BuildJob> one = new ArrayList<>(Arrays.asList(small));
        PlayPause.pause(one, "d", false, freezer);
        check("play".equals(small.request) && small.playPaused && !small.frozen, "the build is asked to stop for play");
        check("pausing".equals(small.state()), "it shows pausing until it stopped");
        check("paused".equals(BuildQueue.pauseState("play")), "a stopped play pause is paused");
        small.status = "paused"; small.request = "";
        PlayPause.resume(one, freezer);
        check("queued".equals(small.status) && !small.playPaused, "it is queued again at Home");

        // a freeze that fails (process already gone) falls back to the stop
        FakeFreezer broken = new FakeFreezer(); broken.works = false;
        BuildJob gone = job("e", "building");
        PlayPause.pause(new ArrayList<>(Arrays.asList(gone)), "e", true, broken);
        check("play".equals(gone.request) && !gone.frozen, "no freeze possible: stop to disk instead");

        // a cancel of a frozen build thaws it first so it can end and clean up
        BuildJob cancelled = job("f", "building");
        List<BuildJob> c = new ArrayList<>(Arrays.asList(cancelled));
        PlayPause.pause(c, "f", true, freezer);
        PlayPause.beforeCancel(cancelled, freezer);
        check(freezer.thawed.contains("f") && !cancelled.frozen, "cancel thaws a frozen build");

        // terminal jobs are left alone
        BuildJob done = job("g", "complete");
        check(!PlayPause.pause(new ArrayList<>(Arrays.asList(done)), null, true, freezer) && !done.playPaused, "finished builds are untouched");
        System.out.println("PlayPauseTest passed");
    }

    static BuildJob job(String id, String status) {
        BuildJob job = new BuildJob(null, id + ".3ds", ".3ds", 64, 1, id, "", new File("/w/" + id));
        job.status = status;
        return job;
    }

    static final class FakeFreezer implements PlayPause.Freezer {
        final List<String> frozen = new ArrayList<>(), thawed = new ArrayList<>();
        boolean works = true;
        @Override public boolean freeze(String jobId) { if (works) frozen.add(jobId); return works; }
        @Override public void thaw(String jobId) { thawed.add(jobId); }
    }

    private static void check(boolean passed, String label) {
        if (!passed) throw new AssertionError(label);
    }
}
