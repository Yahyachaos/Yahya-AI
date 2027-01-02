package de.yahya.ai;

/** Host regression for the actual ROOM-145 failure report and shared recovery helper. */
public final class CelineRoomFloorFailureV80Test {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static final class NoSuppression extends RuntimeException {
        NoSuppression() { super("floor", null, false, true); }
    }

    public static void main(String[] args) {
        int cases = 0;
        for (boolean suppression : new boolean[] {true, false}) {
            for (int diagnostic = 0; diagnostic < 3; diagnostic++) {
                for (boolean cleanupFails : new boolean[] {false, true}) {
                    final int d = diagnostic;
                    RuntimeException floor = suppression ? new RuntimeException("floor") : new NoSuppression();
                    RuntimeException log = new RuntimeException("ROOM-145");
                    RuntimeException cleanup = new RuntimeException("cleanup");
                    int[] counts = {0, 0, 0, 0};
                    boolean[] ready = {false}, quarantine = {false};
                    CelineRoomEnvironmentV80.CleanupReport report =
                            CelineRoomEnvironmentV80.floorBindingFailure(floor, error -> {
                                check(error == floor, "original floor error at diagnosis");
                                counts[0]++;
                                if (d == 1) throw log;
                                if (d == 2) throw floor;
                            });
                    check(report.primary == floor && !report.uncertain, "diagnostic alone must not replace primary or quarantine");
                    check(report.errors.size() == (d == 0 ? 0 : 1), "direct diagnostic failure recorded");
                    if (d != 0) {
                        check(report.errors.get(0) == (d == 1 ? log : floor), "secondary identity retained");
                        check(report.steps.get(0).equals("ROOM-145"), "correct step");
                    }
                    check(!CelineRoomEnvironmentV80.recoverFailedRoom(report, "initial cleanup",
                            () -> ready[0] = false,
                            () -> { counts[1]++; if (cleanupFails) throw cleanup; },
                            () -> quarantine[0] = true,
                            () -> counts[2]++, () -> counts[3]++), "safe false");
                    check(report.primary == floor && !ready[0], "original failure and no READY");
                    check(report.uncertain == cleanupFails && quarantine[0] == cleanupFails, "cleanup quarantine only");
                    check(counts[0] == 1 && counts[1] == 1 && counts[2] == (cleanupFails ? 1 : 0) && counts[3] == 1,
                            "diagnostics and cleanup attempted exactly once");
                    check(report.errors.size() == (d == 0 ? 0 : 1) + (cleanupFails ? 1 : 0), "direct errors retained through cleanup");
                    check(floor.getSuppressed().length == (suppression ? (d == 1 ? 1 : 0) + (cleanupFails ? 1 : 0) : 0),
                            "suppression optional, never self suppression");
                    cases++;
                }
            }
        }
        System.out.println(cases + "/12 ROOM-145 failure combinations PASS");
    }
}
