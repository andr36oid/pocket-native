package io.github.pocketnative;

/** Time estimates from serial console measurements and completed build work. */
final class BuildTiming {
    private BuildTiming() {}

    static int minutes(String title, long bytes) {
        if ("0004000000054000".equals(title)) return 40;
        if ("0004000000055D00".equals(title)) return 155;
        if (bytes <= 0) return 60;
        return (int) Math.min(150, Math.max(12, Math.round(10 + bytes / (32.0 * 1024 * 1024))));
    }

    /** A build finished here: its title, ROM size and the minutes it took. */
    static final class Done {
        final String title;
        final long bytes, minutes;

        Done(String title, long bytes, long minutes) {
            this.title = title;
            this.bytes = bytes;
            this.minutes = minutes;
        }
    }

    /**
     * Learned from the builds finished on this console (owner pick 2026-12-13): the same game again takes its own
     * last time; another game the estimate above times the median of how far off it was for the last 8 builds.
     */
    static int minutes(String title, long bytes, java.util.List<Done> done) {
        int formula = minutes(title, bytes);
        if (done == null || done.isEmpty()) return formula;
        for (int i = done.size() - 1; i >= 0; i--) {
            Done d = done.get(i);
            if (d.minutes > 0 && title != null && title.equalsIgnoreCase(d.title)) return (int) Math.min(600, d.minutes);
        }
        java.util.List<Double> ratios = new java.util.ArrayList<>();
        for (int i = done.size() - 1; i >= 0 && ratios.size() < 8; i--) {
            Done d = done.get(i);
            if (d.minutes > 0) ratios.add(d.minutes / (double) minutes(d.title, d.bytes));
        }
        if (ratios.isEmpty()) return formula;
        java.util.Collections.sort(ratios);
        double median = ratios.size() % 2 == 1 ? ratios.get(ratios.size() / 2)
                : (ratios.get(ratios.size() / 2 - 1) + ratios.get(ratios.size() / 2)) / 2;
        return (int) Math.max(5, Math.min(600, Math.round(formula * median)));
    }

    /** The estimate with what this console learned from its finished builds. */
    static int minutes(android.content.Context context, String title, long bytes) {
        java.util.List<Done> done = new java.util.ArrayList<>();
        try {
            for (BuildJob job : BuildQueue.read(context)) {
                if ("complete".equals(job.status) && job.elapsedMs > 0) {
                    done.add(new Done(job.sourceTitle, job.size, Math.round(job.elapsedMs / 60000.0)));
                }
            }
        } catch (java.io.IOException | RuntimeException unreadable) {
            // the plain estimate
        }
        return minutes(title, bytes, done);
    }

    /** Time left: the learned estimate blended with the measured pace (owner pick 2026-12-14). The first parts
     *  are cheap, so the pace alone said "1 min left" at 11 % of a 14 minute build. The pace counts for as much
     *  as the build is done, and takes over fully between half the estimate and its end. */
    static long remaining(long estimate, long elapsed, long work, long total) {
        if (total <= 0) return Math.max(60_000, estimate - elapsed);
        long bounded = Math.max(0, Math.min(work, total));
        if (bounded >= total) return 0;
        long planned = Math.max(60_000, estimate - elapsed);
        if (bounded == 0) return planned;
        double paced = elapsed * ((total - bounded) / (double) bounded);
        double done = bounded / (double) total;
        // once half the estimate has passed the pace takes over step by step, fully when the estimate runs out
        double late = estimate > 0 ? Math.max(0, Math.min(1.0, 2 * elapsed / (double) estimate - 1)) : 1.0;
        double weight = done + (1 - done) * late;
        return Math.max(0, Math.round(weight * paced + (1 - weight) * planned));
    }
}
