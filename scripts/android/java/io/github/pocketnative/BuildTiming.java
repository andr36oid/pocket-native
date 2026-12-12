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

    static long remaining(long estimate, long elapsed, long work, long total) {
        if (total <= 0 || work <= total / 20) {
            return Math.max(60_000, estimate - elapsed);
        }
        long bounded = Math.min(work, total);
        return Math.max(0, Math.round(elapsed * ((total - bounded) / (double) bounded)));
    }
}
