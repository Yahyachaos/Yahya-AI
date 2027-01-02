package de.yahya.ai;

import java.util.concurrent.atomic.AtomicReference;

/** Host regression for the Room activation/diagnosis and APPLIED publication helpers. */
public final class CelineRoomReferenceLayoutV80Test {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static final class NoSuppression extends RuntimeException {
        NoSuppression() { super("layout", null, false, true); }
    }

    public static void main(String[] args) {
        int cases = 0;
        for (boolean suppression : new boolean[] {true, false}) {
            for (int diagnostic = 0; diagnostic < 3; diagnostic++) {
                final int d = diagnostic;
                RuntimeException primary = suppression ? new RuntimeException("layout") : new NoSuppression();
                RuntimeException secondary = new RuntimeException("diagnostic");
                AtomicReference<CelineRoomEnvironmentV80.CleanupReport> observed = new AtomicReference<>();
                int[] counts = {0, 0};
                boolean ok = CelineRoomReferenceLayoutV80.activateLayout(() -> {
                    counts[0]++;
                    throw primary;
                }, report -> {
                    counts[1]++;
                    observed.set(report);
                    if (d == 1) throw secondary;
                    if (d == 2) throw primary;
                });
                CelineRoomEnvironmentV80.CleanupReport report = observed.get();
                check(!ok && counts[0] == 1 && counts[1] == 1, "failure returns false once");
                check(report.primary == primary && !report.uncertain, "primary preserved; diagnosis is not cleanup");
                check(report.errors.size() == (d == 0 ? 0 : 1), "direct diagnostic failure recorded");
                if (d != 0) {
                    check(report.errors.get(0) == (d == 1 ? secondary : primary), "secondary identity");
                    check(report.steps.get(0).equals("ROOM-159"), "correct step");
                }
                check(primary.getSuppressed().length == (suppression && d == 1 ? 1 : 0), "no self suppression");
                cases++;
            }
        }
        AtomicReference<Object> applied = new AtomicReference<>();
        Object old = new Object(), candidate = new Object();
        for (Object initial : new Object[] {null, old}) {
            applied.set(initial);
            RuntimeException primary = new RuntimeException("success diagnosis failed");
            AtomicReference<Throwable> observed = new AtomicReference<>();
            boolean ok = CelineRoomReferenceLayoutV80.activateLayout(() ->
                    CelineRoomReferenceLayoutV80.publishAppliedAfterDiagnostic(() -> { throw primary; },
                            () -> applied.set(candidate)), report -> observed.set(report.primary));
            check(!ok && applied.get() == initial && observed.get() == primary,
                    "failed success diagnosis cannot publish candidate or overwrite prior entry");
            cases++;
        }
        applied.set(null);
        int[] counts = {0, 0, 0};
        boolean ok = CelineRoomReferenceLayoutV80.activateLayout(() ->
                CelineRoomReferenceLayoutV80.publishAppliedAfterDiagnostic(() -> {
                    check(applied.get() == null, "not published before diagnosis");
                    counts[0]++;
                }, () -> { counts[1]++; applied.set(candidate); }), report -> counts[2]++);
        check(ok && applied.get() == candidate && counts[0] == 1 && counts[1] == 1 && counts[2] == 0,
                "healthy publication once after diagnosis");
        cases++;
        check(CelineRoomReferenceLayoutV80.activateLayout(() -> true, report -> counts[2]++)
                && counts[2] == 0, "healthy cached return does not diagnose failure");
        cases++;
        System.out.println(cases + "/10 ROOM layout activation checks PASS");
    }
}
