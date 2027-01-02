package de.yahya.ai;

/** Executable host regression for the actual Room ceiling helper, not Android proof. */
public final class CelineRoomProofFailurePrecedenceV80Test {
    private static final class Scene implements CelineRoomProofCeilingScopeV80.CeilingScene {
        boolean attached = true;
        RuntimeException detachError, restoreError;
        int restores;
        public boolean isAttached() { return attached; }
        public void detach() { attached = false; if (detachError != null) throw detachError; }
        public void restore() {
            restores++;
            if (restoreError != null) throw restoreError;
            attached = true;
        }
    }
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static Throwable failure(Runnable action) {
        try { action.run(); } catch (Throwable error) { return error; }
        throw new AssertionError("Expected failure");
    }
    public static void main(String[] args) {
        Scene healthy = new Scene();
        CelineRoomProofCeilingScopeV80.run(healthy, () -> check(!healthy.attached));
        check(healthy.attached && healthy.restores == 1);

        Scene frameOnly = new Scene();
        RuntimeException frame = new IllegalArgumentException("frame");
        check(failure(() -> CelineRoomProofCeilingScopeV80.run(frameOnly, () -> { throw frame; })) == frame);
        check(frameOnly.attached && frameOnly.restores == 1);

        Scene both = new Scene();
        RuntimeException restore = new IllegalStateException("restore");
        both.restoreError = restore;
        check(failure(() -> CelineRoomProofCeilingScopeV80.run(both, () -> { throw frame; })) == frame);
        check(frame.getSuppressed().length == 1 && frame.getSuppressed()[0] == restore && both.restores == 1);

        Scene same = new Scene();
        RuntimeException identical = new IllegalStateException("same");
        same.detachError = identical;
        same.restoreError = identical;
        check(failure(() -> CelineRoomProofCeilingScopeV80.run(same, () -> { throw new AssertionError(); })) == identical);
        check(identical.getSuppressed().length == 0 && same.restores == 1);

        Scene restoreOnly = new Scene();
        restoreOnly.restoreError = restore;
        check(failure(() -> CelineRoomProofCeilingScopeV80.run(restoreOnly, () -> {})) == restore);

        RuntimeException primary = new IllegalArgumentException("original frame");
        RuntimeException verify = new IllegalStateException("verify");
        RuntimeException cleanup = new IllegalStateException("cleanup");
        int[] calls = {0, 0};
        check(failure(() -> CelineRoomProofCeilingScopeV80.runPreservingFailure(
                () -> { throw primary; },
                () -> CelineRoomProofCeilingScopeV80.verifyOrFailClosed(
                        () -> { calls[0]++; throw verify; },
                        () -> { calls[1]++; throw cleanup; }))) == primary);
        check(calls[0] == 1 && calls[1] == 1);
        check(primary.getSuppressed().length == 1 && primary.getSuppressed()[0] == verify);
        check(verify.getSuppressed().length == 1 && verify.getSuppressed()[0] == cleanup);

        int[] verified = {0};
        CelineRoomProofCeilingScopeV80.runPreservingFailure(() -> {},
                () -> CelineRoomProofCeilingScopeV80.verifyOrFailClosed(
                        () -> verified[0]++, () -> { throw new AssertionError(); }));
        check(verified[0] == 1);
        check(failure(() -> CelineRoomProofCeilingScopeV80.runPreservingFailure(
                () -> {}, () -> { throw restore; })) == restore);
        System.out.println("ROOM failure precedence: 8/8 scenarios PASS (host Java)");
    }
}
