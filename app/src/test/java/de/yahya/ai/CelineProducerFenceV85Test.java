package de.yahya.ai;

public final class CelineProducerFenceV85Test {
    private static int checks;
    private static final class Fake implements CelineProducerFenceV85.Driver<Object> {
        Object live;
        int insert, flush, poll, destroy;
        boolean failFlush, failDestroy;
        CelineProducerFenceV85.Result result = CelineProducerFenceV85.Result.WAITING;
        public Object insert() { check(live == null); insert++; return live = new Object(); }
        public void flush() { flush++; if (failFlush) throw new IllegalStateException("flush"); }
        public CelineProducerFenceV85.Result poll(Object fence) { check(fence == live); poll++; return result; }
        public void destroy(Object fence) { check(fence == live); destroy++; if (failDestroy) throw new IllegalStateException("destroy"); live = null; }
    }
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("check " + (checks + 1));
        checks++;
    }
    private static void throwsExpected(Runnable action) {
        try { action.run(); throw new AssertionError("expected failure"); }
        catch (IllegalStateException expected) { checks++; }
    }
    public static void main(String[] args) {
        Object a = new Object(), b = new Object();
        Fake f = new Fake();
        CelineProducerFenceV85<Object> gate = new CelineProducerFenceV85<>();
        check(!gate.canCopy(a) && !gate.arm(null, f));
        check(gate.arm(a, f) && f.insert == 1 && f.flush == 1);
        check(!gate.arm(a, f) && !gate.canCopy(a));
        check(gate.poll(a, true, f) && !gate.canCopy(a) && f.destroy == 0);
        f.result = CelineProducerFenceV85.Result.COMPLETE;
        check(!gate.poll(a, true, f) && gate.canCopy(a) && f.destroy == 1);
        check(!gate.arm(a, f) && !gate.canCopy(b));
        check(gate.arm(b, f) && !gate.canCopy(a) && !gate.canCopy(b));
        check(!gate.poll(a, false, f) && f.destroy == 1 && gate.awaiting(b));
        check(!gate.poll(b, false, f) && f.destroy == 2 && !gate.canCopy(b));
        check(gate.arm(b, f));
        gate.retire(f);
        check(!gate.poll(b, true, f) && f.destroy == 3 && !gate.canCopy(b));
        Fake bad = new Fake();
        CelineProducerFenceV85<Object> uncertain = new CelineProducerFenceV85<>();
        bad.failFlush = true;
        throwsExpected(() -> uncertain.arm(a, bad));
        throwsExpected(() -> uncertain.retire(bad));
        check(!uncertain.canCopy(a) && bad.destroy == 0);
        Fake broken = new Fake();
        CelineProducerFenceV85<Object> failed = new CelineProducerFenceV85<>();
        check(failed.arm(a, broken));
        broken.result = CelineProducerFenceV85.Result.COMPLETE;
        broken.failDestroy = true;
        throwsExpected(() -> failed.poll(a, true, broken));
        throwsExpected(() -> failed.retire(broken));
        check(broken.destroy == 1 && !failed.canCopy(a));
        Fake error = new Fake();
        CelineProducerFenceV85<Object> errored = new CelineProducerFenceV85<>();
        check(errored.arm(a, error));
        error.result = CelineProducerFenceV85.Result.ERROR;
        throwsExpected(() -> errored.poll(a, true, error));
        check(!errored.canCopy(a));
        throwsExpected(() -> errored.arm(b, error));
        System.out.println("PASS " + checks + " producer-fence assertions (model only)");
    }
}
