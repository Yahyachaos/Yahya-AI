package de.yahya.ai;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** One process-wide Celine Surface copy at a time; the emulator caller never queues a native wait. */
final class CelineApi29PixelCopyDispatchV85 {
    private static final ThreadPoolExecutor COPY = new ThreadPoolExecutor(
            0, 1, 15L, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, "Celine-PixelCopy");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private static final AtomicReference<Ticket> ACTIVE = new AtomicReference<>();

    // Optional emulator snapshots only: leave a quiet interval after completion.
    // Slow native readbacks must not be followed immediately by another full-size copy.
    static long optionalCooldownMs(long elapsedMs) {
        return Math.min(12000L, Math.max(320L, elapsedMs));
    }

    static Ticket tryAcquire() {
        Ticket ticket = new Ticket();
        return ACTIVE.compareAndSet(null, ticket) ? ticket : null;
    }

    static final class Ticket {
        private boolean returned, claimed, completed;

        synchronized boolean claimCallback() {
            if (claimed || ACTIVE.get() != this) return false;
            claimed = true;
            return true;
        }

        synchronized void callbackFinished() {
            if (!claimed) throw new IllegalStateException("Unclaimed copy callback");
            completed = true;
            releaseIfComplete();
        }

        synchronized void requestReturned() {
            returned = true;
            releaseIfComplete();
        }

        // Only for a request rejected before dispatch, when native code cannot own the bitmap.
        synchronized void abandonBeforeDispatch() {
            if (claimed || returned) throw new IllegalStateException("Copy already admitted");
            claimed = completed = returned = true;
            releaseIfComplete();
        }

        private void releaseIfComplete() {
            if (returned && completed) ACTIVE.compareAndSet(this, null);
        }
    }

    static boolean submit(Runnable request) {
        try {
            COPY.execute(request);
            return true;
        } catch (RejectedExecutionException rejected) {
            return false;
        }
    }

    private CelineApi29PixelCopyDispatchV85() {}
}
