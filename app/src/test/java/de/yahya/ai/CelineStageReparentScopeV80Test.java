package de.yahya.ai;

/** Standalone JVM regression harness for synchronous stage ownership. */
public final class CelineStageReparentScopeV80Test {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
    public static void main(String[] args) {
        CelineStageReparentScopeV80 scope = new CelineStageReparentScopeV80();
        int[] cleanup = {0};
        Runnable clean = () -> { check(!scope.isActive()); cleanup[0]++; };
        scope.run(() -> { check(scope.isActive()); }, () -> true, clean);
        check(!scope.isActive() && cleanup[0] == 0);
        scope.run(() -> check(scope.isActive()), () -> false, clean);
        check(!scope.isActive() && cleanup[0] == 1);
        RuntimeException failure = new RuntimeException("move failed");
        try { scope.run(() -> { throw failure; }, () -> true, clean); throw new AssertionError(); }
        catch (RuntimeException actual) { check(actual == failure); }
        check(!scope.isActive() && cleanup[0] == 2);
        try {
            scope.run(() -> scope.run(() -> {}, () -> true, clean), () -> true, clean);
            throw new AssertionError();
        } catch (IllegalStateException expected) { check(!scope.isActive()); }
        check(cleanup[0] == 3);
        RuntimeException cleanupFailure = new RuntimeException("cleanup failed");
        try {
            scope.run(() -> { throw failure; }, () -> true, () -> { throw cleanupFailure; });
            throw new AssertionError();
        } catch (RuntimeException actual) {
            check(actual == failure && actual.getSuppressed()[0] == cleanupFailure);
        }
        check(!scope.isActive());
        scope.run(() -> check(scope.isActive()), () -> true, clean);
        check(!scope.isActive() && cleanup[0] == 3);
        System.out.println("CelineStageReparentScopeV80Test: 6/6 PASS");
    }
}
