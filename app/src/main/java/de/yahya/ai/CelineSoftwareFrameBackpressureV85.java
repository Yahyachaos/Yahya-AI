package de.yahya.ai;

/** Owner-only bound on submitted software-renderer commands. Not GPU/pixel readiness. */
final class CelineSoftwareFrameBackpressureV85<T> {
    private final CelineProducerFenceV85<T> fence = new CelineProducerFenceV85<>();
    private Object pending;

    void submitted(CelineProducerFenceV85.Driver<T> driver) {
        if (pending != null) throw new IllegalStateException("Previous frame command stream not drained");
        Object epoch = new Object();
        pending = epoch; // retain identity even if insertion/flush fails
        if (!fence.arm(epoch, driver)) throw new IllegalStateException("Missing frame submission fence");
    }

    boolean drained(CelineProducerFenceV85.Driver<T> driver) {
        Object epoch = pending;
        if (epoch == null) return true;
        if (fence.poll(epoch, true, driver)) return false;
        if (!fence.canCopy(epoch)) throw new IllegalStateException("Frame command stream not confirmed");
        pending = null;
        return true;
    }

    boolean pending() { return pending != null; }

    // Only for chain destruction. Cancellation is NOT acknowledgement; the
    // separate post-destroy retirement fence must still complete before a move.
    void discardForRetirement(CelineProducerFenceV85.Driver<T> driver) {
        fence.retire(driver);
        pending = null;
    }
}
