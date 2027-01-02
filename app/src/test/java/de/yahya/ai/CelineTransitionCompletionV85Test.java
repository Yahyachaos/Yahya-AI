package de.yahya.ai;

final class CelineTransitionCompletionV85Test {
    private static int checks;
    private static void check(boolean value) {
        if (!value) throw new AssertionError("check " + (checks + 1));
        ++checks;
    }
    public static void main(String[] args) {
        var state = new CelineTransitionCompletionV85();
        var a = new Object(); var b = new Object();
        var wait = CelineTransitionCompletionV85.Status.WAITING;
        var ready = CelineTransitionCompletionV85.Status.READY;
        var fail = CelineTransitionCompletionV85.Status.FAILED;
        check(state.status(1, a) == fail);
        state.begin(1);
        check(state.status(1, a) == wait);
        check(!state.complete(0, a));
        check(!state.complete(1, null));
        state.fail(1);
        check(state.status(1, a) == fail);
        check(!state.complete(1, a)); // late target pixel after V80 timeout
        state.begin(2);
        state.fail(1); // stale failure cannot retire the new call
        check(state.status(2, b) == wait);
        check(!state.complete(1, a));
        check(state.complete(2, b));
        check(state.status(2, b) == ready);
        check(state.status(2, a) == fail);
        check(state.status(1, b) == fail);
        check(!state.complete(2, a)); // no duplicate completion
        state.begin(3);
        check(state.status(2, b) == fail);
        check(state.status(3, b) == wait);
        check(state.complete(3, a));
        state.fail(3);
        check(state.status(3, a) == fail);
        check(!state.complete(3, a));
        System.out.println("PASS " + checks + " shared transition-completion assertions (model only)");
    }
}
