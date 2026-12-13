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

    static long remaining(long estimate, long elapsed, long work, long total) {
        if (total <= 0 || work <= total / 20) {
            return Math.max(60_000, estimate - elapsed);
        }
        long bounded = Math.min(work, total);
        return Math.max(0, Math.round(elapsed * ((total - bounded) / (double) bounded)));
    }
}
