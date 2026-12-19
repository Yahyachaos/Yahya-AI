package de.yahya.ai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host regression for the actual shared import/teardown cleanup helpers. */
public final class CelineRoomInitialFailureV80Test {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        int cases = 0;
        for (int mode = 0; mode < 6; mode++) {
            for (int diagnostic = 0; diagnostic < 4; diagnostic++) {
                final int m = mode, d = diagnostic;
                Object first = new Object(), second = new Object();
                RuntimeException primary = new RuntimeException("import");
                RuntimeException cleanup = new RuntimeException("cleanup");
                RuntimeException log = new RuntimeException("diagnostic");
                CelineRoomEnvironmentV80.CleanupReport report =
                        new CelineRoomEnvironmentV80.CleanupReport(primary);
                List<Object> owned = CelineRoomEnvironmentV80.collectCleanupAssets(
                        Collections.singletonList(first), Arrays.asList(first, second));
                check(owned.size() == 2 && owned.get(0) == first && owned.get(1) == second,
                        "transfer overlap must not double destroy");
                boolean[] ready = {true}, quarantined = {false};
                List<Object> membership = new ArrayList<>(), destroyed = new ArrayList<>();
                List<Integer> detached = new ArrayList<>();
                int[] cleanupLogs = {0}, primaryLogs = {0};
                boolean result = CelineRoomEnvironmentV80.recoverFailedRoom(report, "initial cleanup",
                        () -> ready[0] = false,
                        () -> CelineRoomEnvironmentV80.cleanupRoomAssets(report, owned,
                                asset -> {
                                    check(!ready[0], "READY before membership");
                                    membership.add(asset);
                                    if (asset == first && m == 1) throw cleanup;
                                    if (asset == first && m == 5) return null;
                                    return asset == first ? new int[] {1, 2} : new int[] {3};
                                }, entity -> {
                                    detached.add(entity);
                                    if (entity == 1 && m == 2) throw cleanup;
                                    if (entity == 1 && m == 4) throw primary;
                                }, asset -> {
                                    destroyed.add(asset);
                                    if (asset == first && m == 3) throw cleanup;
                                }),
                        () -> quarantined[0] = true,
                        () -> {
                            check(quarantined[0], "quarantine precedes diagnostic");
                            cleanupLogs[0]++;
                            if ((d & 1) != 0) throw log;
                        }, () -> {
                            primaryLogs[0]++;
                            if ((d & 2) != 0) throw primary;
                        });
                check(!result && !ready[0] && report.primary == primary, "safe false and primary identity");
                check(report.uncertain == (m != 0) && quarantined[0] == (m != 0), "quarantine status");
                check(primaryLogs[0] == 1 && cleanupLogs[0] == (m == 0 ? 0 : 1), "diagnostic counts");
                check(membership.size() == (m == 0 ? 2 : 1), "unknown dependency stops later queries");
                check(destroyed.size() == (m == 0 ? 2 : m == 3 ? 1 : 0), "no dependent destroy");
                check(detached.size() == (m == 0 ? 3 : m == 1 || m == 5 ? 0 : 2), "safe detach attempts");
                int expectedErrors = (m == 0 ? 0 : 1) + (m != 0 && (d & 1) != 0 ? 1 : 0)
                        + ((d & 2) != 0 ? 1 : 0);
                check(report.errors.size() == expectedErrors && report.steps.size() == expectedErrors,
                        "all directly observed errors retained");
                for (Throwable error : primary.getSuppressed()) check(error != primary, "no self suppression");
                cases++;
            }
        }
        // Auxiliary-only cleanup must also be attempted and quarantine on failure.
        for (boolean fail : new boolean[] {false, true}) {
            RuntimeException primary = new RuntimeException("early import");
            CelineRoomEnvironmentV80.CleanupReport report = new CelineRoomEnvironmentV80.CleanupReport(primary);
            boolean[] quarantine = {false};
            int[] count = {0};
            check(!CelineRoomEnvironmentV80.recoverFailedRoom(report, "initial cleanup", () -> {},
                    () -> { count[0]++; if (fail) throw new IllegalStateException("auxiliary"); },
                    () -> quarantine[0] = true, () -> {}, () -> {}), "auxiliary safe false");
            check(count[0] == 1 && quarantine[0] == fail && report.primary == primary, "auxiliary status");
            cases++;
        }
        System.out.println(cases + "/26 initial failure combinations PASS");
    }
}
