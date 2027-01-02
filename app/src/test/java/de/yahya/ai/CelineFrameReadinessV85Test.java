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
        // #1964: prevent extra owner admissions in the gap before the ticket.
        CelineFrameReadinessV85.Probe first = new CelineFrameReadinessV85.Probe(100);
        check(first.holdsBeforeFirstRequest(25099) && !first.holdsBeforeFirstRequest(25100));
        check(first.bind(frame, 24000) && first.sampleDeadline == 39000);
        check(first.holdsBeforeFirstRequest(38000));
        check(first.takeSample(38000) && first.holdsBeforeFirstRequest(38001));
        // A rejected dispatch has not admitted a ticket and must not drop the hold.
        check(first.takeSample(38124) && first.holdsBeforeFirstRequest(38147));
        first.firstRequestAdmitted();
        check(!first.holdsBeforeFirstRequest(38326));
        check(first.canAccept(frame, 38999) && !first.canAccept(frame, 39000));
        check(first.takeSample(38500) && !first.holdsBeforeFirstRequest(38501));
        check(first.finish() && !first.holdsBeforeFirstRequest(38502));
        CelineFrameReadinessV85.Probe failed = new CelineFrameReadinessV85.Probe(100);
        check(failed.finish() && !failed.holdsBeforeFirstRequest(101));
        CelineFrameReadinessV85.Probe bounded = new CelineFrameReadinessV85.Probe(100);
        check(bounded.bind(frame, 25099) && bounded.holdsBeforeFirstRequest(40098));
        check(!bounded.holdsBeforeFirstRequest(40099) && !bounded.canAccept(frame, 40099));
        System.out.println("CelineFrameReadinessV85Test PASS " + checks + "/" + checks);
    }
}
