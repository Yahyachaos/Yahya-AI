package de.yahya.ai;

/** Generation-bound command-stream retirement, not compositor or pixel evidence. */
final class CelineSurfaceRetirementV85 {
    static final class Request {
        final int surface;
        final long deadline;
        Request(int surface, long deadline) {
            this.surface = surface;
            this.deadline = deadline;
        }
        boolean expired(long now) { return now >= deadline; }
    }

    private Request requested;
    private Request acknowledged;
    private boolean awaitingCreate = true;

    synchronized void invalidateAttachment() { awaitingCreate = true; }
    synchronized void created() { awaitingCreate = false; }
    synchronized boolean allowsChange() { return !awaitingCreate; }
    synchronized boolean ready() { return !awaitingCreate && pending() == null; }

    // UI publishes a new request; the serialized native owner acknowledges it.
    synchronized Request request(int surface, long deadline) {
        awaitingCreate = true;
        requested = new Request(surface, deadline);
        return requested;
    }

    synchronized Request pending() {
        return requested == acknowledged ? null : requested;
    }

    synchronized boolean isCurrent(Request request) {
        return request != null && pending() == request;
    }

    synchronized boolean acknowledge(Request request, long now) {
        if (!isCurrent(request) || request.expired(now)) return false;
        acknowledged = request;
        return true;
    }
}
