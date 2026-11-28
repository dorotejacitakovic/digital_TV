package m11.server.rtsp;

/**
 * Zajednički sat simuliranog LIVE programa (FR-001.01, odgovori tačka 8):
 * pozicija = (sada − početak) mod trajanje, ista za LOW, MEDIUM i HIGH (FR-002.04).
 */
public final class LiveClock {
    public final long epochMs;
    public final long durationMs;

    public LiveClock(long epochMs, long durationMs) {
        this.epochMs = epochMs;
        this.durationMs = durationMs;
    }

    public long loopIndex(long nowMs) {
        return Math.floorDiv(nowMs - epochMs, durationMs);
    }

    public long positionMs(long nowMs) {
        return Math.floorMod(nowMs - epochMs, durationMs);
    }

    /** Zidno vreme u kojem treba poslati medijski trenutak mediaMs u petlji loop. */
    public long wallTimeOf(long loop, long mediaMs) {
        return epochMs + loop * durationMs + mediaMs;
    }
}
