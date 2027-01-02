package de.yahya.ai;

/** Software owner only. A skipped frame is not a GPU submission. */
final class CelineStartupPacingV85 {
    static final long NORMAL_GAP_MS = 4000L;
    static final long STARTUP_SKIP_GAP_MS = 1000L;
    private static final int MAX_SHORT_SKIPS = 2;
    private int render = -1, surface = -1, shortSkips;
    private int waitingRender = -1, attemptedRender = -1;

    // A reattached view can run its first owner tick before a holder exists.
    // Wake that idle tick once the current viewport is actually applied; do not
    // shorten a real native attempt's pacing, including a rejected beginFrame.
    void waitingForSurface(int render) {
        if (attemptedRender != render) waitingRender = render;
    }

    void nativeAttempt(int render) {
        attemptedRender = render;
        waitingRender = -1;
    }

    boolean takeSurfaceWake(int render, boolean currentAndFocused) {
        if (!currentAndFocused || waitingRender != render || attemptedRender == render) return false;
        waitingRender = -1;
        return true;
    }

    long afterSkip(int render, int surface, boolean awaitingVisibility) {
        if (this.render != render || this.surface != surface) {
            this.render = render;
            this.surface = surface;
            shortSkips = 0;
        }
        if (!awaitingVisibility || shortSkips >= MAX_SHORT_SKIPS) return NORMAL_GAP_MS;
        shortSkips++;
        return STARTUP_SKIP_GAP_MS;
    }
}
