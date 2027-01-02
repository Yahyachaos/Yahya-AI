package de.yahya.ai;

/** Owner-thread admission for the first native producer commit of a surface epoch.
 * A command-stream fence is not a GPU fence, displayed pixels, or a deadline extension.
 */
final class CelineProducerFenceV85<T> {
    enum Result { WAITING, COMPLETE, ERROR }

    interface Driver<T> {
        T insert();
        void flush();
        Result poll(T fence);
        void destroy(T fence);
    }

    private Object pendingEpoch;
    private T pendingFence;
    private boolean uncertain;
    private volatile Object committedEpoch;

    // Only this read is shared with the UI and PixelCopy worker.
    boolean canCopy(Object epoch) {
        return epoch != null && committedEpoch == epoch;
    }

    boolean awaiting(Object epoch) {
        return epoch != null && pendingEpoch == epoch;
    }

    // All mutation and native operations are serialized on the Filament owner.
    boolean arm(Object epoch, Driver<T> driver) {
        requireCertain();
        if (epoch == null || canCopy(epoch) || awaiting(epoch)) return false;
        retire(driver);
        try {
            T fence = driver.insert();
            if (fence == null) throw new IllegalStateException("Missing producer fence");
            pendingEpoch = epoch;
            pendingFence = fence;
            driver.flush();
            return true;
        } catch (RuntimeException | Error error) {
            uncertain = true;
            throw error;
        }
    }

    // True requests another nonblocking poll. Stale callbacks cannot retire a newer fence.
    boolean poll(Object epoch, boolean current, Driver<T> driver) {
        if (!awaiting(epoch)) return false;
        requireCertain();
        if (!current) {
            retire(driver);
            return false;
        }
        try {
            Result result = driver.poll(pendingFence);
            if (result == Result.WAITING) return true;
            if (result != Result.COMPLETE) throw new IllegalStateException("Producer fence failed");
            retire(driver);
            committedEpoch = epoch;
            return false;
        } catch (RuntimeException | Error error) {
            uncertain = true;
            committedEpoch = null;
            throw error;
        }
    }

    void retire(Driver<T> driver) {
        committedEpoch = null;
        requireCertain();
        try {
            if (pendingFence != null) driver.destroy(pendingFence);
        } catch (RuntimeException | Error error) {
            // An uncertain native destroy must never be attempted a second time.
            uncertain = true;
            throw error;
        }
        pendingFence = null;
        pendingEpoch = null;
    }

    private void requireCertain() {
        if (uncertain) throw new IllegalStateException("Producer fence ownership unresolved");
    }
}
