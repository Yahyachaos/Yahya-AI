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

    // A successful submission is not pixel evidence. Avoid repeating optional
    // HWUI copies of the same submitted buffer between slow emulator frames.
    static boolean isFreshOptionalSubmission(long submitted, long lastRequested) {
        return submitted > 0L && submitted > lastRequested;
    }

    // A prepared surface move waits for both request return and callback completion.
    static boolean isIdle() { return ACTIVE.get() == null; }

    static Ticket tryAcquire() {
        return tryAcquire(null, 0L);
    }

    // Only the first required emulator visibility copy of this exact submitted frame
    // may defer further owner submissions. The existing pixel deadline is absolute.
    static Ticket tryAcquire(Object startupFrame, long deadline) {
        Ticket ticket = new Ticket(startupFrame, deadline);
        return ACTIVE.compareAndSet(null, ticket) ? ticket : null;
    }

    static boolean holdsStartupFrame(Object frame, long now) {
        Ticket ticket = ACTIVE.get();
        return frame != null && ticket != null && ticket.startupFrame == frame
                && now < ticket.startupDeadline;
    }

    static final class Ticket {
        private final Object startupFrame;
        private final long startupDeadline;
        private boolean returned, claimed, completed;

        Ticket(Object startupFrame, long startupDeadline) {
            this.startupFrame = startupFrame;
            this.startupDeadline = startupDeadline;
        }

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
