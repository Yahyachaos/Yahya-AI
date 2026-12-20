package de.yahya.ai;

/** Host regression of the production request helper; no Android/JNI proof. */
public final class CelineRoomBackdropRequestV80Test {
    private static final class Request {
        boolean current = true, room = true, layout = true, supersedeDuringImport;
        RuntimeException releaseFailure, redrawFailure;
        final StringBuilder calls = new StringBuilder();
        void run() {
            CelineRoomBackdropView.runRoomRequest(() -> current, () -> {
                calls.append('I');
                if (supersedeDuringImport) current = false;
                return room;
            }, () -> { calls.append('L'); return layout; }, () -> {
                calls.append('R');
                if (releaseFailure != null) throw releaseFailure;
            }, () -> {
                calls.append('D');
                if (redrawFailure != null) throw redrawFailure;
            });
        }
        void expect(String expected) { check(expected.contentEquals(calls)); }
    }
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    private static Throwable failure(Runnable action) {
        try { action.run(); } catch (Throwable error) { return error; }
        throw new AssertionError("Expected failure");
    }
    private static Request failedLayout() { Request r = new Request(); r.layout = false; return r; }
    public static void main(String[] args) {
        Request healthy = new Request(); healthy.run(); healthy.expect("ILD");
        Request stale = new Request(); stale.current = false; stale.run(); stale.expect("");
        Request importFail = new Request(); importFail.room = false; importFail.run(); importFail.expect("ID");
        Request superseded = new Request(); superseded.supersedeDuringImport = true;
        superseded.run(); superseded.expect("I");
        Request staleFail = new Request(); staleFail.room = false; staleFail.supersedeDuringImport = true;
        staleFail.run(); staleFail.expect("ID");
        Request layoutFail = failedLayout(); layoutFail.run(); layoutFail.expect("ILRD");
        Request releaseFail = failedLayout(); releaseFail.releaseFailure = new IllegalStateException("release");
        check(failure(releaseFail::run) == releaseFail.releaseFailure); releaseFail.expect("ILRD");
        Request redrawFail = failedLayout(); redrawFail.redrawFailure = new IllegalStateException("redraw");
        check(failure(redrawFail::run) == redrawFail.redrawFailure); redrawFail.expect("ILRD");
        Request both = failedLayout(); both.releaseFailure = new IllegalStateException("release");
        both.redrawFailure = new IllegalStateException("redraw");
        check(failure(both::run) == both.releaseFailure); both.expect("ILRD");
        check(both.releaseFailure.getSuppressed().length == 1
                && both.releaseFailure.getSuppressed()[0] == both.redrawFailure);
        Request same = failedLayout(); same.releaseFailure = new IllegalStateException("same");
        same.redrawFailure = same.releaseFailure;
        check(failure(same::run) == same.releaseFailure); same.expect("ILRD");
        check(same.releaseFailure.getSuppressed().length == 0);
        System.out.println("ROOM backdrop request: 10/10 host scenarios PASS");
    }
}
