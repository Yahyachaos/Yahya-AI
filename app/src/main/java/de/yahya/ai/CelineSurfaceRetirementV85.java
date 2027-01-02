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
    private Request preparedMove;
    private Request authorizedMove;
    private boolean awaitingCreate = true;

    synchronized void invalidateAttachment() { awaitingCreate = true; }
    synchronized void created() {
        awaitingCreate = false;
        preparedMove = authorizedMove = null;
    }
    synchronized boolean allowsChange() { return !awaitingCreate; }
    synchronized boolean ready() { return !awaitingCreate && pending() == null; }

    // UI publishes a new request; the serialized native owner acknowledges it.
    synchronized Request request(int surface, long deadline) {
        awaitingCreate = true;
        preparedMove = authorizedMove = null;
        requested = new Request(surface, deadline);
        return requested;
    }

    synchronized Request prepareMove(int surface, long deadline) {
        if (!ready()) return null;
        preparedMove = request(surface, deadline);
        return preparedMove;
    }

    synchronized boolean isPreparedMove(Request request) {
        return request != null && preparedMove == request && requested == request;
    }

    synchronized boolean preparingMove() {
        return preparedMove != null && authorizedMove == null;
    }

    // Only UI may authorize the immediately following synchronous move. An old
    // acknowledgement, a deadline, or a fresh holder cannot authorize it.
    synchronized boolean authorizeMove(Request request, long now) {
        if (!isPreparedMove(request) || acknowledged != request
                || authorizedMove != null || request.expired(now)) return false;
        authorizedMove = request;
        return true;
    }

    synchronized boolean consumePreparedDestruction() {
        if (authorizedMove == null || authorizedMove != preparedMove
                || authorizedMove != acknowledged || authorizedMove != requested) return false;
        preparedMove = authorizedMove = null;
        return true;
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
