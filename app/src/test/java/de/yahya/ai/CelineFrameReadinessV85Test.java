package de.yahya.ai;

public final class CelineFrameReadinessV85Test {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + (checks + 1));
        checks++;
    }
    public static void main(String[] args) {
        Object room = new Object();
        CelineFrameReadinessV85.Frame frame = new CelineFrameReadinessV85.Frame(2, 1, room);
        CelineFrameReadinessV85.Probe p = new CelineFrameReadinessV85.Probe(100);
        check(!p.takeSample(11000) && p.remaining == 35);
        check(!p.bind(null, 12000) && p.remaining == 35);
        check(p.bind(frame, 14000));
        check(!p.bind(frame, 15000));
        check(p.sampleDeadline == 29000 && p.overallDeadline == 40100);
        check(p.takeSample(14001) && p.remaining == 34);
        check(p.canAccept(frame, 14002));
        check(!p.canAccept(new CelineFrameReadinessV85.Frame(2, 1, room), 14002));
        check(frame.matches(2, 1, room));
        check(!frame.matches(3, 1, room) && !frame.matches(2, 2, room));
        check(!frame.matches(2, 1, new Object()));
        for (int i = 0; i < 34; i++) check(p.takeSample(15000));
        check(!p.takeSample(15001) && p.remaining == 0);
        check(p.canAccept(frame, 15001)); // last in-flight sample may succeed
        check(!p.canAccept(frame, 29000));
        check(p.finish() && !p.finish() && !p.canAccept(frame, 15001));
        CelineFrameReadinessV85.Probe late = new CelineFrameReadinessV85.Probe(100);
        check(!late.bind(frame, 25100) && late.remaining == 35);
        check(late.expired(25100));
        CelineFrameReadinessV85.Probe last = new CelineFrameReadinessV85.Probe(100);
        check(last.bind(frame, 25099) && last.sampleDeadline == 40099);
        check(last.takeSample(40098) && !last.takeSample(40099));
        check(!last.canAccept(frame, 40099));
        System.out.println("CelineFrameReadinessV85Test PASS " + checks + "/" + checks);
    }
}
