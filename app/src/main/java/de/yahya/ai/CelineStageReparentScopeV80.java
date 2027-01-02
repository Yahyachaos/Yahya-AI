package de.yahya.ai;

import java.util.function.BooleanSupplier;

/** One synchronous UI-owned stage move; never retain the room across a failed move. */
final class CelineStageReparentScopeV80 {
    private boolean active;

    boolean isActive() { return active; }

    void run(Runnable move, BooleanSupplier attached, Runnable cleanup) {
        if (active) throw new IllegalStateException("Nested stage reparent");
        active = true;
        boolean completed = false;
        Throwable primary = null;
        try {
            move.run();
            completed = attached.getAsBoolean();
        } catch (RuntimeException | Error failure) {
            primary = failure;
            throw failure;
        } finally {
            active = false;
            if (!completed) {
                try {
                    cleanup.run();
                } catch (RuntimeException | Error cleanupFailure) {
                    if (primary == null) throw cleanupFailure;
                    if (primary != cleanupFailure) primary.addSuppressed(cleanupFailure);
                }
            }
        }
    }
}
