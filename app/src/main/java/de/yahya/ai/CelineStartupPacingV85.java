package de.yahya.ai;

/** Software owner only. A skipped frame is not a GPU submission. */
final class CelineStartupPacingV85 {
    static final long NORMAL_GAP_MS = 4000L;
    static final long STARTUP_SKIP_GAP_MS = 1000L;
    private static final int MAX_SHORT_SKIPS = 2;
    private int render = -1, surface = -1, shortSkips;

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
