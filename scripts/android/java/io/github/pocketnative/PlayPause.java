package io.github.pocketnative;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** A game started from the launcher pauses the builds while it plays (owner ruling 2026-12-14): on a 2 GB
 *  console the running build is frozen in memory and goes on at once, on a 1 GB console it stops with its
 *  finished files kept. Back at Home only the builds paused this way go on; a build the user paused stays. */
final class PlayPause {
    static final String MESSAGE = "Paused while you play.";
    /** 2 GB consoles report about 1.9 GB of memory, 1 GB ones about 0.95 GB. */
    private static final long FREEZE_FLOOR = 1536L << 20;

    interface Freezer {
        /** Stops the job's build processes where they are; false if there is nothing to stop. */
        boolean freeze(String jobId);
        void thaw(String jobId);
    }

    private PlayPause() {}

    static boolean freezes(long totalMemory) { return totalMemory >= FREEZE_FLOOR; }

    /** Pauses every unfinished build that is not paused already; activeId is the one building now. */
    static boolean pause(List<BuildJob> jobs, String activeId, boolean freeze, Freezer freezer) {
        boolean changed = false;
        for (BuildJob job : jobs) {
            if (BuildQueuePolicy.terminal(job.status) || "paused".equals(job.status) || !job.request.isEmpty()) continue;
            job.playPaused = true;
            if (job.jobId.equals(activeId)) {
                if (freeze && freezer.freeze(job.jobId)) {
                    job.frozen = true;
                    job.status = "paused";
                    job.message = MESSAGE;
                } else {
                    job.request = "play";
                }
            } else {
                job.status = "paused";
                job.message = MESSAGE;
            }
            changed = true;
        }
        return changed;
    }

    /** Back at Home: the builds paused for play go on, frozen ones where they were. */
    static boolean resume(List<BuildJob> jobs, Freezer freezer) {
        boolean changed = false;
        for (BuildJob job : jobs) {
            if (!job.playPaused) continue;
            job.playPaused = false;
            if (job.frozen) {
                freezer.thaw(job.jobId);
                job.frozen = false;
                job.status = "building";
            } else if ("play".equals(job.request)) {
                job.request = "";
            } else if ("paused".equals(job.status)) {
                job.status = "queued";
            }
            job.message = "";
            changed = true;
        }
        return changed;
    }

    /** A frozen build can't end; it is let go first so the cancel can stop it and clean up. */
    static void beforeCancel(BuildJob job, Freezer freezer) {
        if (!job.frozen) return;
        freezer.thaw(job.jobId);
        job.frozen = false;
    }

    /** The parent pid from a /proc/<pid>/stat line; the name in brackets may hold spaces and brackets. */
    static int parentOf(String stat) {
        int close = stat == null ? -1 : stat.lastIndexOf(')');
        if (close < 0) return -1;
        String[] rest = stat.substring(close + 1).trim().split(" ");
        try {
            return rest.length > 1 ? Integer.parseInt(rest[1]) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** The root and every process under it, parents before their children. */
    static List<Integer> tree(Map<Integer, Integer> parents, int root) {
        List<Integer> out = new ArrayList<>();
        out.add(root);
        for (int i = 0; i < out.size(); i++) {
            int parent = out.get(i);
            List<Integer> children = new ArrayList<>();
            for (Map.Entry<Integer, Integer> e : parents.entrySet()) if (e.getValue() == parent) children.add(e.getKey());
            children.sort(null);
            out.addAll(children);
        }
        return out;
    }
}
