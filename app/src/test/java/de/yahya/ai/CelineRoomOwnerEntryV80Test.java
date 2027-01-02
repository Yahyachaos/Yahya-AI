package de.yahya.ai;

/** Host regression for the synchronous owner guard used by both Room entries. */
public final class CelineRoomOwnerEntryV80Test {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        int[] calls = {0};
        int cases = 0;
        check(!CelineRoomEnvironmentV80.runOwnerRoomEntry(false, () -> {
            calls[0]++;
            return true;
        }) && calls[0] == 0, "foreign owner cannot activate or publish");
        cases++;
        check(!CelineRoomEnvironmentV80.runOwnerRoomEntry(false, () -> {
            throw new AssertionError("foreign owner touched activation");
        }), "foreign owner never invokes potentially throwing activation");
        cases++;
        check(CelineRoomEnvironmentV80.runOwnerRoomEntry(true, () -> {
            calls[0]++;
            return true;
        }) && calls[0] == 1, "healthy owner activates exactly once");
        cases++;
        check(!CelineRoomEnvironmentV80.runOwnerRoomEntry(true, () -> {
            calls[0]++;
            return false;
        }) && calls[0] == 2, "owner failure remains false, no retry");
        cases++;
        RuntimeException failure = new RuntimeException("activation");
        try {
            CelineRoomEnvironmentV80.runOwnerRoomEntry(true, () -> {
                calls[0]++;
                throw failure;
            });
            throw new AssertionError("owner exception was swallowed");
        } catch (RuntimeException observed) {
            check(observed == failure && calls[0] == 3, "owner exception identity, no retry");
        }
        cases++;
        System.out.println(cases + "/5 ROOM owner-entry checks PASS");
    }
}
