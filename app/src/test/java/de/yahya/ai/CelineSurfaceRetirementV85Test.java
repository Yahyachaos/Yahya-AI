package de.yahya.ai;

public final class CelineSurfaceRetirementV85Test {
    private static int checks;
    private static void check(boolean value) {
        if (!value) throw new AssertionError("check " + (checks + 1));
        checks++;
    }
    public static void main(String[] args) throws Exception {
        CelineSurfaceRetirementV85 state = new CelineSurfaceRetirementV85();
        check(state.pending() == null && !state.ready() && !state.allowsChange());
        state.created();
        check(state.ready() && state.allowsChange());
        state.invalidateAttachment();
        check(!state.ready() && !state.allowsChange());
        // Reattach can precede SurfaceHolder destruction; no old generation is ready.
        check(state.pending() == null && !state.ready());
        var a = state.request(4, 100);
        check(state.pending() == a && a.surface == 4);
        check(state.isCurrent(a) && !state.ready());
        state.created();
        check(state.allowsChange() && !state.ready());
        check(!a.expired(99) && a.expired(100));
        check(!state.acknowledge(a, 100) && state.pending() == a);
        var b = state.request(7, 200);
        check(!state.isCurrent(a) && state.isCurrent(b) && !state.allowsChange());
        check(!state.acknowledge(a, 90));
        check(state.pending() == b);
        java.util.concurrent.atomic.AtomicBoolean acknowledged = new java.util.concurrent.atomic.AtomicBoolean();
        Thread owner = new Thread(() -> acknowledged.set(state.acknowledge(b, 199)));
        owner.start(); owner.join();
        check(acknowledged.get() && state.pending() == null && !state.ready());
        state.created();
        check(state.ready());
        check(!state.acknowledge(b, 199));
        var c = state.request(7, 300);
        check(c != b && state.pending() == c);
        check(!state.acknowledge(b, 201));
        check(!state.acknowledge(null, 201));
        check(state.acknowledge(c, 201));
        check(state.pending() == null && !state.ready());
        state.created();
        check(state.ready());
        System.out.println("PASS " + checks + " surface-retirement assertions (model only)");
    }
}
