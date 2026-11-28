package m11.core.model;

/**
 * Potvrđeno stanje reprodukcije (API 9.8 PlaybackStatus): getStatus() vraća poslednji snimak bez čekanja.
 * Prikaz koristi samo ove potvrđene vrednosti (TR-011, FR-028, FR-034/035).
 */
public final class PlaybackStatus {
    public final String serviceId;
    public final long sessionId;
    public final long routeId;
    /** null dok nema potvrđene reprodukcije. */
    public final PlaybackMode mode;
    /** Zaostatak za LIVE ivicom u ms (FR-029). */
    public final long lagMs;
    /** Prikaz zaostatka kao LIVE unutar praga (FR-029.04). */
    public final boolean atLive;
    /** Kvalitet sadržaja na poziciji reprodukcije (FR-034). */
    public final Quality playingQuality;
    /** Globalno izabrani (potvrđeni) kvalitet (FR-035). */
    public final Quality selectedQuality;
    /** Kvalitet čija je promena u toku (null ako nema) – „promena u toku“ (t. 15). */
    public final Quality pendingQuality;
    public final boolean tuning;
    public final int volume;
    public final boolean muted;
    public final boolean videoAvailable;
    public final boolean signalLost;
    /** Popunjenost bafera u ms (US-024). */
    public final long bufferedMs;

    public PlaybackStatus(String serviceId, long sessionId, long routeId, PlaybackMode mode, long lagMs, boolean atLive,
                          Quality playingQuality, Quality selectedQuality, Quality pendingQuality, boolean tuning,
                          int volume, boolean muted, boolean videoAvailable, boolean signalLost, long bufferedMs) {
        this.serviceId = serviceId;
        this.sessionId = sessionId;
        this.routeId = routeId;
        this.mode = mode;
        this.lagMs = lagMs;
        this.atLive = atLive;
        this.playingQuality = playingQuality;
        this.selectedQuality = selectedQuality;
        this.pendingQuality = pendingQuality;
        this.tuning = tuning;
        this.volume = volume;
        this.muted = muted;
        this.videoAvailable = videoAvailable;
        this.signalLost = signalLost;
        this.bufferedMs = bufferedMs;
    }

    /** Tekst pozicije: „LIVE“ ili „−00:05“ (t. 13). */
    public String positionText() {
        if (mode == null) return "";
        if (atLive && mode != PlaybackMode.PAUSED) return "LIVE";
        long s = Math.round(lagMs / 1000.0);
        return String.format("−%02d:%02d", s / 60, s % 60);
    }

    @Override
    public String toString() {
        return "Status[" + serviceId + " " + mode + " " + positionText() + " igra " + playingQuality + " izabran "
                + selectedQuality + (pendingQuality != null ? " → " + pendingQuality : "") + (tuning ? " TUNING" : "")
                + " zvuk " + volume + (muted ? " MUTE" : "") + (signalLost ? " BEZ SIGNALA" : "")
                + (videoAvailable ? " video" : "") + "]";
    }
}
