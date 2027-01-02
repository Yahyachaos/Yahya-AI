package de.yahya.ai;

/** Host regression for the actual Room cached-failure control flow. */
public final class CelineRoomCachedFailureV80Test {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        int cases = 0;
        for (int mask = 0; mask < 16; mask++) {
            final int m = mask;
            RuntimeException primary = new RuntimeException("drift");
            RuntimeException cleanup = new RuntimeException("cleanup");
            RuntimeException diagnostic = new RuntimeException("diagnostic");
            CelineRoomEnvironmentV80.CleanupReport report =
                    new CelineRoomEnvironmentV80.CleanupReport(primary);
            boolean[] active = {true}, quarantined = {false};
            int[] cleaned = {0}, logged = {0}, cleanupLogged = {0};
            boolean result = CelineRoomEnvironmentV80.recoverCachedRoom(report,
                    () -> active[0] = false,
                    () -> {
                        check(!active[0], "READY must be revoked before cleanup");
                        cleaned[0]++;
                        if ((m & 1) != 0) throw cleanup;
                        if ((m & 2) != 0) report.record("observed detach", primary, true);
                    },
                    () -> quarantined[0] = true,
                    () -> {
                        check(quarantined[0], "quarantine before cleanup diagnostic");
                        cleanupLogged[0]++;
                        if ((m & 4) != 0) throw diagnostic;
                    },
                    () -> {
                        check(!active[0] && cleaned[0] == 1, "diagnostic before invalidation/cleanup");
                        logged[0]++;
                        if ((m & 8) != 0) throw primary;
                    });
            boolean uncertain = (m & 3) != 0;
            check(!result && !active[0] && cleaned[0] == 1 && logged[0] == 1, "safe false");
            check(report.primary == primary, "primary identity");
            check(report.uncertain == uncertain && quarantined[0] == uncertain, "cleanup status");
            check(cleanupLogged[0] == (uncertain ? 1 : 0), "cleanup diagnostic count");
            int count = ((m & 1) != 0 ? 1 : (m & 2) != 0 ? 1 : 0)
                    + (uncertain && (m & 4) != 0 ? 1 : 0) + ((m & 8) != 0 ? 1 : 0);
            check(report.errors.size() == count && report.steps.size() == count, "separate errors");
            for (Throwable error : primary.getSuppressed()) check(error != primary, "self suppression");
            cases++;
        }
        System.out.println(cases + "/16 cached failure combinations PASS");
    }
}
