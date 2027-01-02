package de.yahya.ai;

/** UI-owner state for the single, generation-bound CALL/HOME cover completion. */
final class CelineTransitionCompletionV85 {
    enum Status { WAITING, READY, FAILED }
    private long epoch = -1;
    private Object verifiedFrame;
    private Status state = Status.FAILED;

    void begin(long generation) {
        epoch = generation;
        verifiedFrame = null;
        state = Status.WAITING;
    }

    boolean complete(long generation, Object frame) {
        if (generation != epoch || state != Status.WAITING || frame == null) return false;
        verifiedFrame = frame;
        state = Status.READY;
        return true;
    }

    void fail(long generation) {
        if (generation != epoch) return;
        verifiedFrame = null;
        state = Status.FAILED;
    }

    Status status(long generation, Object frame) {
        if (generation != epoch || state == Status.FAILED) return Status.FAILED;
        if (state == Status.WAITING) return Status.WAITING;
        return frame != null && verifiedFrame == frame ? Status.READY : Status.FAILED;
    }
}
