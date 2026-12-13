package io.github.pocketnative;

/** Build space check (owner pick 2026-12-13): before a build is queued, not halfway through it. */
public final class BuildSpaceTest {
    private static int failed;

    private static void check(String name, Object want, Object got) {
        boolean ok = want.equals(got);
        System.out.println((ok ? "ok    " : "FAIL  ") + name + (ok ? "" : ": want " + want + " got " + got));
        if (!ok) failed++;
    }

    public static void main(String[] args) throws Exception {
        long gib = 1L << 30, mib = 1L << 20;
        check("a small game needs 1 GiB of work space on top", 256 * mib + gib, BuildJob.required(256 * mib, false));
        check("a big game half its size on top", 4 * gib + 2 * gib, BuildJob.required(4 * gib, false));
        check("an encrypted one is copied twice", 2 * 4 * gib + 2 * gib, BuildJob.required(4 * gib, true));
        check("fits on the roomiest volume", true, BuildJob.fits(3 * gib, new long[] {1 * gib, 5 * gib}));
        check("fits nowhere", false, BuildJob.fits(3 * gib, new long[] {1 * gib, 2 * gib}));
        check("no volume known: do not block", true, BuildJob.fits(3 * gib, new long[0]));
        check("gigabytes for people", "1.3", BuildJob.gigabytes(1342177280L));
        if (failed > 0) { System.out.println(failed + " FAILED"); System.exit(1); }
        System.out.println("ALL PASSED (BuildSpace)");
    }
}
