package m11.core.api;

import m11.core.model.ErrorCode;

/** Neposredna potvrda prihvatanja ili odbijanja zahteva (API 9.2). Prihvatanje nije završetak (TR-008). */
public final class Ack {
    public final boolean accepted;
    public final long requestId;
    public final ErrorCode reason;

    private Ack(boolean accepted, long requestId, ErrorCode reason) {
        this.accepted = accepted;
        this.requestId = requestId;
        this.reason = reason;
    }

    public static Ack accepted(long requestId) {
        return new Ack(true, requestId, null);
    }

    public static Ack rejected(ErrorCode reason) {
        return new Ack(false, -1, reason);
    }

    @Override
    public String toString() {
        return accepted ? "ACCEPTED #" + requestId : "REJECTED " + reason;
    }
}
