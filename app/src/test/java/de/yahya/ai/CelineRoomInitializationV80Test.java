package de.yahya.ai;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Host regression for the actual Room initialization/failure helper. */
public final class CelineRoomInitializationV80Test {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static final class NoSuppression extends RuntimeException {
        NoSuppression() { super("init", null, false, true); }
    }

    public static void main(String[] args) throws Exception {
        int cases = 0;
        for (boolean suppression : new boolean[] {true, false}) {
            for (int diagnostic = 0; diagnostic < 3; diagnostic++) {
                final int d = diagnostic;
                Map<Object, Object> states = new WeakHashMap<>();
                Object key = new Object(), other = new Object(), healthy = new Object();
                states.put(other, healthy);
                RuntimeException primary = suppression ? new RuntimeException("init") : new NoSuppression();
                RuntimeException secondary = new RuntimeException("diagnostic");
                AtomicReference<CelineRoomEnvironmentV80.CleanupReport> observed = new AtomicReference<>();
                int[] counts = {0, 0};
                boolean[] held = {true};
                Object result = CelineRoomEnvironmentV80.getOrCreateRoomState(states, key,
                        () -> { counts[0]++; throw primary; }, report -> {
                            counts[1]++;
                            held[0] = Thread.holdsLock(states);
                            observed.set(report);
                            if (d == 1) throw secondary;
                            if (d == 2) throw primary;
                        });
                CelineRoomEnvironmentV80.CleanupReport report = observed.get();
                check(result == null && !states.containsKey(key), "failed construction not published");
                check(states.get(other) == healthy && !held[0], "unrelated state and unlocked diagnostic");
                check(counts[0] == 1 && counts[1] == 1, "exactly one construction and diagnosis");
                check(report.primary == primary && !report.uncertain, "original failure, no cleanup quarantine");
                check(report.errors.size() == (d == 0 ? 0 : 1), "direct diagnostic failure recorded");
                if (d != 0) {
                    check(report.errors.get(0) == (d == 1 ? secondary : primary), "secondary identity");
                    check(report.steps.get(0).equals("ROOM-199"), "correct step");
                }
                check(primary.getSuppressed().length == (suppression && d == 1 ? 1 : 0), "no self suppression");
                cases++;
            }
        }
        Map<Object, Object> states = new WeakHashMap<>();
        Object key = new Object(), created = new Object(), failed = new Object();
        int[] counts = {0, 0};
        check(CelineRoomEnvironmentV80.getOrCreateRoomState(states, key,
                () -> { counts[0]++; return created; }, report -> counts[1]++) == created
                && states.get(key) == created && counts[0] == 1 && counts[1] == 0, "healthy creation");
        cases++;
        check(CelineRoomEnvironmentV80.getOrCreateRoomState(states, key,
                () -> { counts[0]++; return new Object(); }, report -> counts[1]++) == created
                && counts[0] == 1 && counts[1] == 0, "healthy reuse");
        cases++;
        AtomicReference<Object> concurrent = new AtomicReference<>();
        AtomicReference<Throwable> checked = new AtomicReference<>();
        Exception construction = new Exception("checked construction failure");
        Object result = CelineRoomEnvironmentV80.getOrCreateRoomState(states, failed,
                () -> { throw construction; }, report -> {
                    checked.set(report.primary);
                    FutureTask<Object> read = new FutureTask<>(() -> {
                        synchronized (states) { return states.get(key); }
                    });
                    Thread thread = new Thread(read);
                    thread.setDaemon(true);
                    thread.start();
                    try { concurrent.set(read.get(2, TimeUnit.SECONDS)); }
                    catch (Exception error) { throw new AssertionError(error); }
                });
        check(result == null && concurrent.get() == created && checked.get() == construction
                && !states.containsKey(failed), "unrelated synchronized read during diagnostic");
        cases++;
        System.out.println(cases + "/9 ROOM initialization checks PASS");
    }
}
