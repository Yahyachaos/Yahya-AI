package de.yahya.ai;

/** Owner-thread-only native call state; a thrown call never certifies closure. */
final class CelineNativeFrameTransactionV85 {
    private Object chain;
    private int surface, render;
    private boolean retirementMutation;

    void enterFrame(Object chain, int surface, int render) {
        requireIdle();
        if (chain == null) throw new IllegalStateException("Missing frame chain");
        this.chain = chain;
        this.surface = surface;
        this.render = render;
    }

    // Only a normal beginFrame(false) or successful endFrame may close it.
    void closeFrame(Object chain, int surface, int render) {
        if (this.chain == null || this.chain != chain || this.surface != surface
                || this.render != render || retirementMutation) {
            throw new IllegalStateException("Mismatched native frame completion");
        }
        this.chain = null;
    }

    boolean isIdle() { return chain == null && !retirementMutation; }

    void requireIdle() {
        if (!isIdle()) {
            throw new IllegalStateException("Native frame/retirement unresolved: surface="
                    + surface + " render=" + render + " frame=" + (chain != null)
                    + " retirement=" + retirementMutation);
        }
    }

    // Admission must happen on the owner when queued work actually executes,
    // before Room can remove its state or mutate any native resource.
    boolean runIdleOperation(Runnable operation,
            java.util.function.Consumer<IllegalStateException> blocked) {
        try {
            requireIdle();
        } catch (IllegalStateException unresolved) {
            blocked.accept(unresolved);
            return false;
        }
        operation.run();
        return true;
    }

    void beginRetirementMutation() {
        requireIdle();
        retirementMutation = true;
    }

    // This is a Java native-call completion, not a GPU fence/presentation proof.
    void finishRetirementMutation() {
        if (!retirementMutation || chain != null) {
            throw new IllegalStateException("Mismatched native retirement completion");
        }
        retirementMutation = false;
    }
}
