package de.yahya.ai;

/** Readiness admission is separate from the unchanged real-pixel sampling budget. */
final class CelineFrameReadinessV85 {
    static final long INIT_MS = 25_000L;
    static final long SAMPLE_MS = 15_000L;
    static final int MAX_SAMPLES = 35;

    static final class Frame {
        final int surface, render;
        final Object room;
        Frame(int surface, int render, Object room) {
            this.surface = surface;
            this.render = render;
            this.room = room;
        }
        boolean matches(int surface, int render, Object room) {
            return this.surface == surface && this.render == render && this.room == room;
        }
    }

    static final class Probe {
        final long initDeadline, overallDeadline;
        long sampleDeadline;
        // The owner reads the pre-ticket admission window, never the UI's sample count.
        private volatile long firstRequestDeadline;
        volatile Frame frame;
        int remaining = MAX_SAMPLES;
        boolean terminal;

        Probe(long now) {
            initDeadline = now + INIT_MS;
            overallDeadline = initDeadline + SAMPLE_MS;
            firstRequestDeadline = initDeadline;
        }
        boolean expired(long now) {
            return now >= (frame == null ? initDeadline : sampleDeadline);
        }
        boolean bind(Frame ready, long now) {
            if (terminal || frame != null || ready == null || expired(now)) return false;
            frame = ready;
            sampleDeadline = Math.min(overallDeadline, now + SAMPLE_MS);
            firstRequestDeadline = sampleDeadline;
            return true;
        }
        boolean takeSample(long now) {
            if (terminal || frame == null || expired(now) || remaining <= 0) return false;
            remaining--;
            return true;
        }
        boolean canAccept(Frame current, long now) {
            return !terminal && frame != null && frame == current && !expired(now);
        }
        boolean holdsBeforeFirstRequest(long now) {
            return now < firstRequestDeadline;
        }
        void firstRequestAdmitted() {
            firstRequestDeadline = 0L;
        }
        boolean finish() {
            if (terminal) return false;
            terminal = true;
            firstRequestDeadline = 0L;
            return true;
        }
    }

    private CelineFrameReadinessV85() {}
}
