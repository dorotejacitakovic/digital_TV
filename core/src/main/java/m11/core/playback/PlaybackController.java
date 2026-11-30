package m11.core.playback;

import m11.core.buffer.Segment;
import m11.core.buffer.TimeshiftBuffer;
import m11.core.model.Notice;
import m11.core.model.PlaybackMode;
import m11.core.model.Quality;
import m11.core.platform.Diag;

import java.util.function.Consumer;

/**
 * MW-09 Playback Controller – SC-03 Timeshift &amp; Playback. Lokalni režimi LIVE / PAUSED / DELAYED, pozicija,
 * zaostatak i prikazani kvalitet. Pause/Resume/Go LIVE su lokalni: ne šalju RTSP komande i ne zaustavljaju prijem
 * (D10, FR-024.05). Koristi se samo iz niti middleware-a.
 */
public final class PlaybackController {
    public enum State { INACTIVE, STARTING, LIVE, PAUSED, DELAYED, STALLED }

    /** Ishod lokalne operacije (Pause, Resume, Go LIVE) ili pripreme nove sesije. */
    public interface Done {
        void finished(boolean success, String error);
    }

    private static final String TAG = "PLAY";
    private final TimeshiftBuffer buffer;
    private final PlayerPort player;
    private final Diag diag;
    private final long liveThresholdMs;
    private Consumer<Notice> notices = n -> { };

    private State state = State.INACTIVE;
    private long token = 0;
    /** Operacija koja čeka prvi kadar posle prepare (start sesije, Resume sa repozicijom, Go LIVE). */
    private Done pendingFirstFrame;
    private PlaybackMode modeAfterFirstFrame;
    private long pausePts = -1;
    /** Reproduktivna pozicija (ključni kadar) na ili pre pozicije pauze – odatle se nastavlja. */
    private long pauseOffset = -1;
    private Quality pauseQuality;
    private long lastPts = -1;
    private boolean videoAvailable;

    private int volume;
    private boolean muted;
    private VolumeOutput volumeOutput;

    /** Primena jačine: podrazumevano direktno playeru; na Androidu kroz TvView.setStreamVolume (t. 21). */
    public interface VolumeOutput {
        void apply(float volume);
    }

    public PlaybackController(TimeshiftBuffer buffer, PlayerPort player, Diag diag, long liveThresholdMs, int initialVolume) {
        this.buffer = buffer;
        this.player = player;
        this.diag = diag;
        this.liveThresholdMs = liveThresholdMs;
        this.volume = initialVolume;
        this.volumeOutput = player::setVolume;
    }

    public void setNoticeSink(Consumer<Notice> sink) {
        this.notices = sink;
    }

    public void setVolumeOutput(VolumeOutput out) {
        this.volumeOutput = out;
        applyVolume();
    }

    public State state() {
        return state;
    }

    /** Potvrđeni korisnički režim; null u INACTIVE/STARTING (prikaz čekanja). */
    public PlaybackMode mode() {
        switch (state) {
            case LIVE: return PlaybackMode.LIVE;
            case PAUSED: return PlaybackMode.PAUSED;
            case DELAYED: return PlaybackMode.DELAYED;
            case STALLED: return modeAfterFirstFrame;
            default: return null;
        }
    }

    public boolean isVideoAvailable() {
        return videoAvailable;
    }

    // ------------------------------------------------------------------ sesija (P01, P02, P13)

    /** P13: nova sesija ili release – odbacuje stari čitač, pending i poziciju. */
    public void deactivate() {
        token++;
        player.stop();
        if (pendingFirstFrame != null) {
            Done d = pendingFirstFrame;
            pendingFirstFrame = null;
            d.finished(false, "otkazano");
        }
        state = State.INACTIVE;
        pausePts = -1;
        pauseOffset = -1;
        lastPts = -1;
        videoAvailable = false;
    }

    /**
     * P01: ruta je spremna (bafer ima reproduktivnu poziciju) – priprema čitanja od najnovije pozicije.
     * done se poziva na prvi kadar (P02) – to je signal spremnosti za Session Manager (SC-02 M02).
     */
    public boolean startLive(Done done) {
        long pos = buffer.newestPlayable();
        if (pos < 0) return false;
        deactivate();
        state = State.STARTING;
        prepare(pos, true, PlaybackMode.LIVE, done);
        diag.i(TAG, "STARTING od pozicije " + pos);
        return true;
    }

    private void prepare(long offset, boolean play, PlaybackMode modeOnFirstFrame, Done done) {
        token++;
        pendingFirstFrame = done;
        modeAfterFirstFrame = modeOnFirstFrame;
        player.prepare(token, buffer, offset, play);
    }

    // ------------------------------------------------------------------ događaji playera (S)

    public void onFirstFrame(long t) {
        if (t != token) return; // zastareo događaj (FR-046.04)
        videoAvailable = true;
        if (modeAfterFirstFrame != null) {
            state = modeAfterFirstFrame == PlaybackMode.LIVE ? State.LIVE
                    : modeAfterFirstFrame == PlaybackMode.DELAYED ? State.DELAYED : State.PAUSED;
        }
        diag.i(TAG, "prvi kadar → " + state);
        Done d = pendingFirstFrame;
        pendingFirstFrame = null;
        if (d != null) d.finished(true, null);
    }

    /** Tokom odložene reprodukcije sledeći deo je prepisan: skok na najstariji dostupni deo (t. 14, D17). */
    public void onReadExpired(long t) {
        if (t != token || state == State.INACTIVE) return;
        if (pendingFirstFrame != null) {
            // Priprema (npr. nastavak od najstarijeg dela posle prepisane pauze) je prepisana pre prvog kadra:
            // ponavlja se, a operacija koja čeka prvi kadar ostaje ista (inače bi ostala bez ishoda).
            PlaybackMode m = modeAfterFirstFrame != null ? modeAfterFirstFrame : PlaybackMode.DELAYED;
            long pos = m == PlaybackMode.LIVE ? buffer.newestPlayable() : buffer.oldestPlayable();
            Done d = pendingFirstFrame;
            if (pos < 0) {
                pendingFirstFrame = null;
                state = State.STALLED;
                d.finished(false, "nema dostupnog sadržaja");
                return;
            }
            diag.w(TAG, "pozicija pripreme prepisana pre prvog kadra – ponovo od " + pos);
            prepare(pos, true, m, d);
            return;
        }
        if (state == State.PAUSED) {
            // Player je u pauzi čitao unapred, a taj deo je prepisan. Slika ostaje na kadru pauze;
            // o nastavku odlučuje resume() prema poziciji pauze u baferu (FR-026).
            diag.i(TAG, "u pauzi: deo koji je player učitao unapred je prepisan (bez akcije do nastavka)");
            return;
        }
        long oldest = buffer.oldestPlayable();
        if (oldest < 0) {
            state = State.STALLED;
            return;
        }
        diag.w(TAG, "pozicija čitanja prepisana – nastavak od najstarijeg dela");
        notices.accept(Notice.PAUSE_POSITION_EXPIRED);
        PlaybackMode m = state == State.PAUSED ? PlaybackMode.PAUSED : PlaybackMode.DELAYED;
        prepare(oldest, state != State.PAUSED, m, null);
    }

    public void onPlaybackError(long t, String message) {
        if (t != token) return;
        diag.e(TAG, "greška playera: " + message);
        state = State.STALLED; // P11
        videoAvailable = false;
        Done d = pendingFirstFrame;
        pendingFirstFrame = null;
        if (d != null) d.finished(false, message);
    }

    // ------------------------------------------------------------------ lokalne komande (U → P03–P06)

    public boolean canPause() {
        return state == State.LIVE || state == State.DELAYED;
    }

    public boolean canResume() {
        return state == State.PAUSED;
    }

    public boolean canGoLive() {
        return state == State.PAUSED || state == State.DELAYED;
    }

    /** P03: pamti stvarnu poziciju P i kvalitet; prijem i upis se ne zaustavljaju (FR-024.02–05). */
    public void pause(Done done) {
        pausePts = player.currentPts();
        pauseOffset = pausePts >= 0 ? buffer.playableForPtsOrOldest(pausePts) : -1;
        Segment s = pausePts >= 0 ? buffer.segmentForPts(pausePts) : null;
        pauseQuality = s != null ? s.quality : null;
        player.pause();
        state = State.PAUSED;
        diag.i(TAG, "PAUSED na PTS " + pausePts + " (ključni kadar na poziciji " + pauseOffset + ", zaostatak "
                + lagMs() + " ms)");
        done.finished(true, null);
    }

    /**
     * P04/P05: nastavak od P ako je dostupna (FR-025.02), inače od najstarije reproduktivne pozicije uz
     * obaveštenje (FR-026.01–03). Režim DELAYED ili LIVE prema zaostatku (FR-025.03, t. 13).
     */
    public void resume(Done done) {
        // Nastavak uvek kreće iz našeg bafera (jedini izvor istine o poziciji), a ne iz sadržaja koji je player
        // učitao unapred tokom pauze: od ključnog kadra na/pre pozicije pauze (tolerancija ≤ 1 GOP, t. 13).
        if (pauseOffset >= 0 && buffer.isAvailable(pauseOffset)) {
            long lag = buffer.lagMsForPts(pausePts);
            PlaybackMode m = lag > liveThresholdMs ? PlaybackMode.DELAYED : PlaybackMode.LIVE;
            diag.i(TAG, "nastavak od pozicije pauze " + pauseOffset + ", zaostatak " + lag + " ms → " + m);
            prepare(pauseOffset, true, m, done);
            return;
        }
        long oldest = buffer.oldestPlayable();
        if (oldest < 0) {
            done.finished(false, "nema dostupnog sadržaja");
            return;
        }
        diag.w(TAG, "pozicija pauze prepisana – nastavak od najstarije reproduktivne pozicije " + oldest);
        notices.accept(Notice.PAUSE_POSITION_EXPIRED); // FR-026.03
        prepare(oldest, true, PlaybackMode.DELAYED, done); // FR-026.02
    }

    /** P06: najnovija reproduktivna pozicija, ista sesija, bez RTSP komande (FR-027.01–04); bafer se čuva (P1). */
    public void goLive(Done done) {
        long pos = buffer.newestPlayable();
        if (pos < 0) {
            done.finished(false, "nema dostupnog sadržaja");
            return;
        }
        prepare(pos, true, PlaybackMode.LIVE, done);
    }

    // ------------------------------------------------------------------ vremenski događaj (T, P07/P09)

    /** Periodično osvežavanje zaostatka (FR-029.02); DELAYED → LIVE kada se dostigne prag (P07). */
    public void tick() {
        long pts = player.currentPts();
        if (pts >= 0 && state != State.PAUSED) lastPts = pts;
        if (state == State.DELAYED) {
            long lag = lagMs();
            if (lag >= 0 && lag <= liveThresholdMs) {
                state = State.LIVE;
                diag.i(TAG, "DELAYED → LIVE (zaostatak " + lag + " ms)");
            }
        }
    }

    /** FR-029.01/03: zaostatak prikazane pozicije (u pauzi – pozicije pauze). */
    public long lagMs() {
        long pts = state == State.PAUSED ? pausePts : (lastPts >= 0 ? lastPts : player.currentPts());
        if (pts < 0) return 0;
        long lag = buffer.lagMsForPts(pts);
        if (lag < 0) return buffer.window().availableMs(); // pozicija je prepisana: najveći mogući zaostatak
        return lag;
    }

    public boolean atLive() {
        return state != State.PAUSED && lagMs() <= liveThresholdMs;
    }

    /** FR-034.01–03: kvalitet segmenta na poziciji prikaza; u pauzi – na poziciji pauze. */
    public Quality playingQuality() {
        if (state == State.PAUSED) return pauseQuality;
        long pts = lastPts >= 0 ? lastPts : player.currentPts();
        Segment s = pts >= 0 ? buffer.segmentForPts(pts) : null;
        return s != null ? s.quality : null;
    }

    // ------------------------------------------------------------------ zvuk (HLR-014–019)

    public int volume() {
        return volume;
    }

    public boolean muted() {
        return muted;
    }

    /** FR-014/015: ograničeno na 0–100. „+“ tokom mute-a uključuje zvuk (t. 21). */
    public void setVolume(int level) {
        volume = Math.max(0, Math.min(100, level));
        muted = false;
        applyVolume();
    }

    /** FR-017/018: mute čuva podešenu jačinu i šalje 0; unmute vraća podešenu. */
    public void setMuted(boolean m) {
        muted = m;
        applyVolume();
    }

    private void applyVolume() {
        volumeOutput.apply(muted ? 0f : volume / 100f);
    }
}
