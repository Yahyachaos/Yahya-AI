package de.yahya.ai;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Android 10 PixelCopy may synchronously wait for a graphics buffer. Never queue a second wait. */
final class CelineApi29PixelCopyDispatchV85 {
    private static final ThreadPoolExecutor COPY = new ThreadPoolExecutor(
            0, 1, 15L, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, "Celine-PixelCopy-API29");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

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
