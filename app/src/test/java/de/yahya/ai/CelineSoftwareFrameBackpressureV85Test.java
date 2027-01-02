package de.yahya.ai;

public final class CelineSoftwareFrameBackpressureV85Test {
    private static int checks;
    private static final class Fake implements CelineProducerFenceV85.Driver<Object> {
        Object live;
        int insert, flush, poll, destroy;
        boolean failFlush, failDestroy, missing;
        CelineProducerFenceV85.Result result = CelineProducerFenceV85.Result.WAITING;
        public Object insert() { check(live == null); insert++; return missing ? null : (live = new Object()); }
        public void flush() { flush++; if (failFlush) throw new IllegalStateException("flush"); }
        public CelineProducerFenceV85.Result poll(Object fence) { check(fence == live); poll++; return result; }
        public void destroy(Object fence) { check(fence == live); destroy++; if (failDestroy) throw new IllegalStateException("destroy"); live = null; }
    }
    private static void check(boolean value) {
        if (!value) throw new AssertionError("check " + (checks + 1));
        checks++;
    }
    private static void reject(Runnable action) {
        try { action.run(); throw new AssertionError("expected failure"); }
        catch (IllegalStateException expected) { checks++; }
    }
    public static void main(String[] args) {
        Fake f = new Fake();
        CelineSoftwareFrameBackpressureV85<Object> gate = new CelineSoftwareFrameBackpressureV85<>();
        check(gate.drained(f) && !gate.pending() && f.poll == 0);
        gate.submitted(f);
        check(gate.pending() && f.insert == 1 && f.flush == 1);
        for (int i = 0; i < 10; i++) check(!gate.drained(f));
        reject(() -> gate.submitted(f));
        check(f.insert == 1 && f.destroy == 0);
        f.result = CelineProducerFenceV85.Result.COMPLETE;
        check(gate.drained(f) && !gate.pending() && f.destroy == 1);
        check(gate.drained(f) && f.poll == 11);
        gate.submitted(f);
        f.result = CelineProducerFenceV85.Result.WAITING;
        check(!gate.drained(f) && f.insert == 2);
        gate.discardForRetirement(f);
        check(!gate.pending() && f.destroy == 2);
        gate.submitted(f);
        check(!gate.drained(f) && f.insert == 3); // no inherited completion
        f.result = CelineProducerFenceV85.Result.ERROR;
        reject(() -> gate.drained(f));
        reject(() -> gate.submitted(f));
        reject(() -> gate.discardForRetirement(f));
        check(gate.pending() && f.destroy == 2);
        Fake broken = new Fake();
        CelineSoftwareFrameBackpressureV85<Object> bad = new CelineSoftwareFrameBackpressureV85<>();
        broken.failFlush = true;
        reject(() -> bad.submitted(broken));
        reject(() -> bad.drained(broken));
        reject(() -> bad.discardForRetirement(broken));
        check(bad.pending() && broken.destroy == 0);
        Fake lost = new Fake();
        CelineSoftwareFrameBackpressureV85<Object> missing = new CelineSoftwareFrameBackpressureV85<>();
        lost.missing = true;
        reject(() -> missing.submitted(lost));
        reject(() -> missing.drained(lost));
        check(missing.pending());
        Fake destroy = new Fake();
        CelineSoftwareFrameBackpressureV85<Object> unsafe = new CelineSoftwareFrameBackpressureV85<>();
        unsafe.submitted(destroy);
        destroy.result = CelineProducerFenceV85.Result.COMPLETE;
        destroy.failDestroy = true;
        reject(() -> unsafe.drained(destroy));
        reject(() -> unsafe.discardForRetirement(destroy));
        check(unsafe.pending() && destroy.destroy == 1);
        System.out.println("PASS " + checks + " frame backpressure assertions (mock driver only)");
    }
}
