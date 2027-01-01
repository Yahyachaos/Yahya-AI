package de.yahya.ai;

public final class CelineSurfaceCopyAdmissionV85Test {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
        System.out.println("PASS " + message);
    }
    public static void main(String[] args) throws Exception {
        CelineApi29PixelCopyDispatchV85.Ticket first = CelineApi29PixelCopyDispatchV85.tryAcquire();
        check(first != null, "initial visibility copy admitted");
        check(CelineApi29PixelCopyDispatchV85.tryAcquire() == null, "competing snapshot rejected");
        first.requestReturned();
        check(CelineApi29PixelCopyDispatchV85.tryAcquire() == null, "async callback pending still excludes all copies");
        check(first.claimCallback(), "exactly one native callback claims ticket");
        check(!first.claimCallback(), "duplicate callback rejected");
        check(CelineApi29PixelCopyDispatchV85.tryAcquire() == null, "callback evaluation still owns admission");
        first.callbackFinished();
        CelineApi29PixelCopyDispatchV85.Ticket second = CelineApi29PixelCopyDispatchV85.tryAcquire();
        check(second != null && !first.claimCallback(), "new ticket not affected by stale callback");
        check(second.claimCallback(), "callback may precede native return");
        second.callbackFinished();
        check(CelineApi29PixelCopyDispatchV85.tryAcquire() == null, "callback-first order retains native ownership");
        second.requestReturned();
        CelineApi29PixelCopyDispatchV85.Ticket refused = CelineApi29PixelCopyDispatchV85.tryAcquire();
        check(refused != null, "next request after both completions");
        refused.abandonBeforeDispatch();
        CelineApi29PixelCopyDispatchV85.Ticket finalTicket = CelineApi29PixelCopyDispatchV85.tryAcquire();
        check(finalTicket != null && !refused.claimCallback(), "pre-dispatch rejection releases only its own ticket");
        finalTicket.abandonBeforeDispatch();
        System.out.println(checks + "/" + checks + " admission checks passed; no native Android assertion");
    }
}
