package de.yahya.ai;

/** Host regression of the production lifecycle helper; no Android/JNI proof. */
public final class CelineRoomBackdropLifecycleV80Test {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static Throwable failure(Runnable action) {
        try { action.run(); } catch (Throwable error) { return error; }
        throw new AssertionError("Expected failure");
    }
    private static void exercise(boolean changed, RuntimeException actionFailure,
            RuntimeException finishFailure) {
        StringBuilder calls = new StringBuilder();
        Runnable invoke = () -> CelineRoomBackdropView.runRoomLifecycle(changed, () -> {
            calls.append('A');
            if (actionFailure != null) throw actionFailure;
        }, () -> {
            calls.append('F');
            if (finishFailure != null) throw finishFailure;
        });
        if (!changed || (actionFailure == null && finishFailure == null)) {
            invoke.run();
        } else {
            Throwable expected = actionFailure != null ? actionFailure : finishFailure;
            check(failure(invoke) == expected);
            if (actionFailure != null) {
                Throwable[] suppressed = actionFailure.getSuppressed();
                boolean distinct = finishFailure != null && finishFailure != actionFailure;
                check(suppressed.length == (distinct ? 1 : 0));
                if (distinct) check(suppressed[0] == finishFailure);
            }
        }
        check((changed ? "AF" : "").contentEquals(calls));
    }
    public static void main(String[] args) {
        exercise(false, new IllegalStateException("unused action"), new IllegalStateException("unused finish"));
        exercise(true, null, null);
        exercise(true, new IllegalStateException("release"), null);
        exercise(true, new IllegalStateException("activation"), null);
        exercise(true, null, new IllegalStateException("super detach"));
        exercise(true, null, new IllegalStateException("invalidate"));
        exercise(true, new IllegalStateException("release"), new IllegalStateException("super detach"));
        exercise(true, new IllegalStateException("activation"), new IllegalStateException("invalidate"));
        RuntimeException same = new IllegalStateException("same");
        exercise(true, same, same);
        System.out.println("ROOM backdrop lifecycle: 9/9 host scenarios PASS");
    }
}
