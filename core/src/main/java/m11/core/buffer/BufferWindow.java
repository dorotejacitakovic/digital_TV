package m11.core.buffer;

import m11.core.model.Quality;

/**
 * Snimak dostupnog intervala bafera (API 9.8 BufferWindow). Pozicije su logički pomeraji u bajtovima
 * (monotono rastu kroz ceo život bafera); reproduktivne pozicije su početci ključnih kadrova.
 */
public final class BufferWindow {
    public final long sessionId;
    public final long oldestOffset;
    public final long writeOffset;
    /** Najstarija i najnovija reproduktivna pozicija (-1 ako još nema ključnog kadra). */
    public final long oldestPlayable;
    public final long newestPlayable;
    /** Medijsko vreme (ms, vremenska osa bafera) LIVE ivice i najstarije reproduktivne pozicije. */
    public final long liveTimeMs;
    public final long oldestPlayableTimeMs;
    public final long bytes;
    public final int segments;
    public final Quality writingQuality;

    BufferWindow(long sessionId, long oldestOffset, long writeOffset, long oldestPlayable, long newestPlayable,
                 long liveTimeMs, long oldestPlayableTimeMs, long bytes, int segments, Quality writingQuality) {
        this.sessionId = sessionId;
        this.oldestOffset = oldestOffset;
        this.writeOffset = writeOffset;
        this.oldestPlayable = oldestPlayable;
        this.newestPlayable = newestPlayable;
        this.liveTimeMs = liveTimeMs;
        this.oldestPlayableTimeMs = oldestPlayableTimeMs;
        this.bytes = bytes;
        this.segments = segments;
        this.writingQuality = writingQuality;
    }

    /** Dužina raspoloživog reproduktivnog intervala u ms (popunjenost bafera, US-024). */
    public long availableMs() {
        return oldestPlayable < 0 ? 0 : Math.max(0, liveTimeMs - oldestPlayableTimeMs);
    }

    @Override
    public String toString() {
        return "Bafer[" + availableMs() / 1000.0 + " s, " + bytes / 1024 + " KiB, segmenata " + segments
                + ", upis " + writingQuality + "]";
    }
}
