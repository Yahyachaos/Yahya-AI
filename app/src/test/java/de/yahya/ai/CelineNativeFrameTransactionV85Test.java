package de.yahya.ai;

public final class CelineNativeFrameTransactionV85Test {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + (checks + 1));
        checks++;
    }
    private static boolean rejected(Runnable action) {
        try { action.run(); return false; }
        catch (IllegalStateException expected) { return true; }
    }
    private static final class FakeNative {
        final CelineNativeFrameTransactionV85 transaction = new CelineNativeFrameTransactionV85();
        final Object chain = new Object();
        int renders, ends, destroys, flushes, removals;
        RuntimeException primary;
        void frame(String fault, boolean skip, boolean invalidate) {
            final int admittedSurface = 2, admittedRender = 7;
            try {
                transaction.enterFrame(chain, admittedSurface, admittedRender);
                if ("begin".equals(fault)) throw new IllegalStateException("begin");
                if (skip) { transaction.closeFrame(chain, admittedSurface, admittedRender); return; }
                int currentSurface = invalidate ? 3 : admittedSurface;
                renders++;
                if ("render".equals(fault)) throw new IllegalStateException("render");
                ends++;
                if ("end".equals(fault)) throw new IllegalStateException("end");
                // The admitted identity, never the newly published UI epoch.
                transaction.closeFrame(chain, admittedSurface, admittedRender);
                check(currentSurface == (invalidate ? 3 : 2));
            } catch (RuntimeException error) { primary = error; }
        }
        void retire(String fault) {
            try {
                transaction.beginRetirementMutation();
                destroys++;
                if ("destroy".equals(fault)) throw new IllegalStateException("destroy");
                flushes++;
                if ("flush".equals(fault)) throw new IllegalStateException("flush false");
                transaction.finishRetirementMutation();
                removals++;
            } catch (RuntimeException error) { if (primary == null) primary = error; }
        }
    }
    private static void checkRoomDispatch(FakeNative nativeOwner, boolean allow) {
        final boolean[] roomPresent = {true};
        final int[] mutations = {0}, blocked = {0};
        RuntimeException primary = nativeOwner.primary;
        Runnable release = () -> {
            if (roomPresent[0]) { roomPresent[0] = false; mutations[0]++; }
        };
        java.util.function.Consumer<IllegalStateException> reject = error -> {
            blocked[0]++;
            if (nativeOwner.primary == null) nativeOwner.primary = error;
        };
        // Both independently queued detach callers must cross the same gate.
        check(nativeOwner.transaction.runIdleOperation(release, reject) == allow);
        check(nativeOwner.transaction.runIdleOperation(release, reject) == allow);
        check(mutations[0] == (allow ? 1 : 0) && roomPresent[0] != allow);
        check(blocked[0] == (allow ? 0 : 2) && nativeOwner.primary == primary);
    }

    private static void roomDispatchChecks() {
        for (boolean skip : new boolean[]{false, true}) {
            FakeNative good = new FakeNative(); good.frame("", skip, false);
            checkRoomDispatch(good, true);
        }
        for (String fault : new String[]{"begin", "render", "end"}) {
            FakeNative bad = new FakeNative(); bad.frame(fault, false, false);
            checkRoomDispatch(bad, false);
        }
        for (String fault : new String[]{"destroy", "flush"}) {
            FakeNative bad = new FakeNative(); bad.frame("", false, false); bad.retire(fault);
            checkRoomDispatch(bad, false);
        }
        // A genuine operation exception is not an admission rejection.
        CelineNativeFrameTransactionV85 idle = new CelineNativeFrameTransactionV85();
        RuntimeException failure = new IllegalStateException("room operation failed");
        try {
            idle.runIdleOperation(() -> { throw failure; }, e -> { throw new AssertionError(e); });
            throw new AssertionError("operation failure lost");
        } catch (RuntimeException error) { check(error == failure && idle.isIdle()); }
    }

    public static void main(String[] args) {
        FakeNative healthy = new FakeNative();
        healthy.frame("", false, false); healthy.retire("");
        check(healthy.renders == 1 && healthy.ends == 1 && healthy.destroys == 1 && healthy.removals == 1);
        FakeNative skipped = new FakeNative();
        skipped.frame("", true, false); skipped.retire("");
        check(skipped.renders == 0 && skipped.ends == 0 && skipped.removals == 1);
        FakeNative voluntary = new FakeNative();
        voluntary.frame("", false, true); voluntary.retire("");
        check(voluntary.ends == 1 && voluntary.removals == 1);
        for (String fault : new String[]{"begin", "render", "end"}) {
            FakeNative bad = new FakeNative(); bad.frame(fault, false, false);
            RuntimeException primary = bad.primary;
            check(primary != null && !bad.transaction.isIdle());
            bad.retire(""); bad.retire("");
            check(bad.destroys == 0 && bad.flushes == 0 && bad.removals == 0 && bad.primary == primary);
            check(rejected(() -> bad.transaction.enterFrame(new Object(), 3, 8)));
        }
        for (String fault : new String[]{"destroy", "flush"}) {
            FakeNative bad = new FakeNative(); bad.frame("", false, false); bad.retire(fault);
            RuntimeException primary = bad.primary;
            bad.retire("");
            check(bad.destroys == 1 && bad.removals == 0 && !bad.transaction.isIdle() && bad.primary == primary);
        }
        CelineNativeFrameTransactionV85 state = new CelineNativeFrameTransactionV85();
        Object chain = new Object(); state.enterFrame(chain, 2, 7);
        check(rejected(() -> state.closeFrame(new Object(), 2, 7)) && !state.isIdle());
        check(rejected(() -> state.closeFrame(chain, 3, 7)) && !state.isIdle());
        check(rejected(() -> state.closeFrame(chain, 2, 8)) && !state.isIdle());
        state.closeFrame(chain, 2, 7); check(state.isIdle());
        check(rejected(() -> state.closeFrame(chain, 2, 7)));
        roomDispatchChecks();
        System.out.println("CelineNativeFrameTransactionV85Test PASS " + checks + "/" + checks);
    }
}
