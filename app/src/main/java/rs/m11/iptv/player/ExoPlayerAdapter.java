package rs.m11.iptv.player;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.TsExtractor;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import m11.core.buffer.TimeshiftBuffer;
import m11.core.platform.Diag;
import m11.core.playback.PlayerPort;

/**
 * MW-10 Playback Adapter: povezuje Timeshift bafer (MW-08) sa Media3 ExoPlayer-om (AND-04). Player radi
 * softverski A/V demux iz TS-a i koristi MediaCodec/AudioTrack/Surface (PAL), D25. Adapter ne odlučuje o režimu –
 * to radi Playback Controller (MW-09); ovde se samo izvršavaju prepare/play/pause/stop i javljaju događaji.
 *
 * <p>ExoPlayer se koristi isključivo iz glavne niti (Looper); pozivi iz niti middleware-a se prosleđuju Handler-om.
 */
@UnstableApi
public final class ExoPlayerAdapter implements PlayerPort {
    /** Obaveštenja za TIF sesiju (TIF-01): stvarni prikaz videa i promena rezolucije. */
    public interface VideoListener {
        void onVideoRendered();
    }

    private static final String TAG = "PLAYER";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExoPlayer exo;
    private final Diag diag;
    private final List<VideoListener> videoListeners = new CopyOnWriteArrayList<>();
    private volatile Events events;
    private volatile long token;
    /** PTS ključnog kadra od kog je player pripremljen (pozicija 0 playera), iz bafera. */
    private volatile long basePts = -1;
    /** Prvi PES PTS koji je DataSource predao playeru – za proveru baze (dijagnostika). */
    private volatile long firstPts = -1;
    private volatile long currentPts = -1;
    private BufferDataSource source;

    // Nadzor sata playera: pozicija mora da napreduje brzinom realnog vremena (Timeshift zaostatak, FR-029).
    private volatile int audioSinkErrors;
    private volatile boolean audioDisabled;
    private volatile String audioDisabledReason;
    private long clockLastPos = -1, clockLastWall;
    private long clockSumPos, clockSumWall;
    private int clockStrikes, lastSinkErrors;

    /** Da li je audio trag isključen jer audio izlaz uređaja ne radi ispravno (dijagnostika, tehnički panel). */
    public boolean isAudioDisabled() {
        return audioDisabled;
    }

    /** Broj prikazanih kadrova tokom aktivne reprodukcije. Poziva se iz glavne niti. */
    public int playingFrameCount() {
        DecoderCounters counters = exo.getVideoDecoderCounters();
        if (!exo.isPlaying() || counters == null) return -1;
        counters.ensureUpdated();
        return counters.renderedOutputBufferCount;
    }

    public String audioDisabledReason() {
        return audioDisabledReason;
    }

    public ExoPlayerAdapter(Context context, Diag diag) {
        this.diag = diag;
        // Mali bafer playera: brz start blizu LIVE ivice; Timeshift je u našem baferu, ne u playeru.
        DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(1_500, 4_000, 500, 1_000)
                .build();
        exo = new ExoPlayer.Builder(context, new M11RenderersFactory(context, diag)).setLoadControl(load).build();
        // Zvuk: medijski izlaz bez upravljanja audio fokusom (TV ulaz u sopstvenoj aplikaciji), puna jačina dok
        // TIF sesija ne javi onSetStreamVolume (t. 21).
        exo.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(), false);
        exo.setVolume(1f);
        exo.addAnalyticsListener(new AnalyticsListener() {
            @Override
            public void onAudioDecoderInitialized(EventTime t, String decoderName, long initializedTimestampMs,
                                                  long initializationDurationMs) {
                diag.i(TAG, "audio dekoder: " + decoderName);
            }

            @Override
            public void onVideoDecoderInitialized(EventTime t, String decoderName, long initializedTimestampMs,
                                                  long initializationDurationMs) {
                diag.i(TAG, "video dekoder: " + decoderName);
            }

            @Override
            public void onAudioInputFormatChanged(EventTime t, Format f, DecoderReuseEvaluation e) {
                diag.i(TAG, "audio format: " + f.sampleMimeType + " " + f.sampleRate + " Hz, " + f.channelCount + " kan.");
            }

            @Override
            public void onAudioSinkError(EventTime t, Exception e) {
                audioSinkErrors++;
                diag.e(TAG, "audio izlaz (AudioTrack) greška: " + e);
            }

            @Override
            public void onAudioCodecError(EventTime t, Exception e) {
                diag.e(TAG, "audio dekoder greška: " + e);
            }

            @Override
            public void onAudioUnderrun(EventTime t, int bufferSize, long bufferSizeMs, long elapsedSinceLastFeedMs) {
                diag.w(TAG, "audio underrun (" + elapsedSinceLastFeedMs + " ms bez podataka)");
            }

            @Override
            public void onVolumeChanged(EventTime t, float volume) {
                diag.i(TAG, "jačina playera: " + volume);
            }

            @Override
            public void onDroppedVideoFrames(EventTime t, int droppedFrames, long elapsedMs) {
                diag.w(TAG, "odbačeno video kadrova: " + droppedFrames);
            }
        });
        exo.addListener(new Player.Listener() {
            @Override
            public void onRenderedFirstFrame() {
                long t = token;
                diag.i(TAG, "prvi prikazani kadar (token " + t + ")");
                Events e = events;
                if (e != null) e.onFirstFrame(t);
                for (VideoListener l : videoListeners) l.onVideoRendered();
            }

            @Override
            public void onTracksChanged(Tracks tracks) {
                boolean present = false, selected = false;
                for (Tracks.Group g : tracks.getGroups()) {
                    if (g.getType() == C.TRACK_TYPE_AUDIO) {
                        present = true;
                        selected |= g.isSelected();
                    }
                }
                diag.i(TAG, "AUDIO trag: " + (!present ? "NE POSTOJI u toku koji player čita"
                        : selected ? "izabran" : "postoji, ali NIJE izabran (parametri: isključeni tipovi "
                        + exo.getTrackSelectionParameters().disabledTrackTypes + ")"));
                for (Tracks.Group g : tracks.getGroups()) {
                    for (int i = 0; i < g.length; i++) {
                        Format f = g.getTrackFormat(i);
                        diag.i(TAG, "track " + (g.getType() == C.TRACK_TYPE_AUDIO ? "AUDIO" : g.getType() == C.TRACK_TYPE_VIDEO
                                ? "VIDEO" : "OSTALO") + ": " + f.sampleMimeType + " izabran=" + g.isTrackSelected(i)
                                + " podržan=" + g.isTrackSupported(i));
                    }
                }
            }

            @Override
            public void onVideoSizeChanged(VideoSize size) {
                diag.i(TAG, "rezolucija videa: " + size.width + "x" + size.height);
            }

            @Override
            public void onPlayerError(PlaybackException error) {
                long t = token;
                Events e = events;
                if (e == null) return;
                if (isExpired(error)) {
                    diag.w(TAG, "čitanje bafera: pozicija prepisana");
                    e.onReadExpired(t);
                } else {
                    diag.e(TAG, "greška playera: " + error.getErrorCodeName() + " – " + error.getMessage());
                    e.onPlaybackError(t, error.getErrorCodeName());
                }
            }
        });
        scheduleDiag();
        scheduleClockWatch();
        // Pozicija prikaza → PTS toka (za zaostatak i prikazani kvalitet), osvežava se u glavnoj niti.
        main.post(new Runnable() {
            @Override
            public void run() {
                long base = basePts >= 0 ? basePts : firstPts;
                if (base >= 0 && exo.getPlaybackState() != Player.STATE_IDLE) {
                    currentPts = (base + exo.getCurrentPosition() * 90L) & ((1L << 33) - 1);
                }
                main.postDelayed(this, 100);
            }
        });
    }

    /**
     * Svake sekunde: odnos napredovanja pozicije playera i realnog vremena. Kada audio izlaz (npr. na emulatoru)
     * ne radi ispravno, sat playera (vođen zvukom) skače napred: reprodukcija se ubrzava i sustiže LIVE, a zaostatak
     * se ne održava. Ako je napredovanje u dva uzastopna prozora od 5 s brže od 1,15× realnog vremena ili se
     * greške audio izlaza ponavljaju, audio trag se isključuje i player prelazi na sistemski sat.
     */
    private void scheduleClockWatch() {
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                long now = android.os.SystemClock.elapsedRealtime();
                if (exo.isPlaying()) {
                    long pos = exo.getCurrentPosition();
                    if (clockLastPos >= 0) {
                        long dp = pos - clockLastPos, dw = now - clockLastWall;
                        if (dp >= 0 && dp < 10_000) {
                            clockSumPos += dp;
                            clockSumWall += dw;
                        }
                    }
                    clockLastPos = pos;
                } else {
                    clockLastPos = -1;
                }
                clockLastWall = now;
                if (clockSumWall >= 5_000) {
                    double ratio = (double) clockSumPos / clockSumWall;
                    int newErrors = audioSinkErrors - lastSinkErrors;
                    lastSinkErrors = audioSinkErrors;
                    diag.i(TAG, String.format(java.util.Locale.ROOT,
                            "brzina reprodukcije %.2f× realnog vremena, greške audio izlaza: %d", ratio, newErrors));
                    boolean bad = ratio > 1.15 || newErrors >= 3;
                    clockStrikes = bad ? clockStrikes + 1 : 0;
                    if (clockStrikes >= 2) {
                        diag.w(TAG, "reprodukcija ne prati realno vreme (audio izlaz ili dekoder ne stižu) – "
                                + "proveriti dekoder i audio izlaz uređaja");
                    }
                    clockSumPos = 0;
                    clockSumWall = 0;
                }
                main.postDelayed(this, 1_000);
            }
        }, 1_000);
    }

    /** Audio trag mora biti uključen (HLR-014–019); poništava eventualno ranije isključenje u ovoj instanci. */
    private void ensureAudioEnabled() {
        TrackSelectionParameters cur = exo.getTrackSelectionParameters();
        if (cur.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)) {
            diag.w(TAG, "audio trag je bio isključen – ponovo se uključuje");
        }
        exo.setTrackSelectionParameters(cur.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .build());
        audioDisabled = false;
        audioDisabledReason = null;
    }

    /** Periodični dijagnostički zapis (svakih 5 s): pozicija, PTS, bafer playera, jačina, audio format. */
    private void scheduleDiag() {
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (exo.getPlaybackState() != Player.STATE_IDLE) {
                    Format a = exo.getAudioFormat();
                    diag.i(TAG, "stanje=" + exo.getPlaybackState() + " svira=" + exo.isPlaying() + " pozicija="
                            + exo.getCurrentPosition() + " ms, učitano do=" + exo.getBufferedPosition() + " ms, PTS="
                            + currentPts + ", jačina=" + exo.getVolume() + ", audio="
                            + (a != null ? a.sampleMimeType : "NEMA"));
                }
                main.postDelayed(this, 5_000);
            }
        }, 5_000);
    }

    private static boolean isExpired(Throwable t) {
        while (t != null) {
            if (t instanceof BufferExpiredException) return true;
            t = t.getCause();
        }
        return false;
    }

    public void addVideoListener(VideoListener l) {
        videoListeners.add(l);
    }

    public void removeVideoListener(VideoListener l) {
        videoListeners.remove(l);
    }

    /**
     * Surface koji dostavlja TIF sesija (FR-047.04). Iz glavne niti se primenjuje odmah: ExoPlayer tada sačeka da
     * kodek otpusti stari Surface, pa dekoder nikad ne crta u Surface koji je u međuvremenu uništen.
     */
    public void setSurface(Surface surface) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            exo.setVideoSurface(surface);
        } else {
            main.post(() -> exo.setVideoSurface(surface));
        }
    }

    /** Jačina iz TIF sesije (onSetStreamVolume, FR-047.06). */
    public void setVolumeDirect(float v) {
        main.post(() -> {
            exo.setVolume(v);
            diag.i(TAG, "jačina iz TIF sesije: " + v);
        });
    }

    @Override
    public void setEvents(Events events) {
        this.events = events;
    }

    @Override
    public void prepare(long t, TimeshiftBuffer buffer, long startOffset, boolean playWhenReady) {
        main.post(() -> {
            long keyPts = buffer.keyPtsAt(startOffset);
            TimeshiftBuffer.Reader reader = buffer.openReader(startOffset);
            TsSource src = reader == null ? null
                    : (dst, off, len, timeoutMs) -> buffer.read(reader, dst, off, len, timeoutMs);
            start(t, src, keyPts, playWhenReady);
        });
    }

    /**
     * Opšti ulaz za pripremu: izvor MPEG-TS-a (npr. bafer nativnog middleware-a kroz JNI) i PTS ključnog kadra od
     * kog izvor počinje. Token i događaji ({@link Events}) imaju isto značenje kao kod {@link #prepare}.
     */
    public void prepareSource(long t, TsSource src, long keyPts, boolean playWhenReady) {
        main.post(() -> start(t, src, keyPts, playWhenReady));
    }

    /** Glavna nit. src == null: početna pozicija više nije u baferu (EXPIRED). */
    private void start(long t, TsSource src, long keyPts, boolean playWhenReady) {
        token = t;
        firstPts = -1;
        currentPts = -1;
        basePts = keyPts;
        if (source != null) source.shutdown();
        if (src == null) {
            Events e = events;
            if (e != null) e.onReadExpired(t);
            return;
        }
        final long myToken = t;
        BufferDataSource ds = new BufferDataSource(src, pts -> {
            if (token != myToken) return;
            firstPts = pts;
            diag.i(TAG, "prvi PES PTS " + pts + ", ključni kadar " + basePts
                    + (basePts >= 0 && pts != basePts ? " (razlika " + (pts - basePts) / 90 + " ms)" : ""));
        });
        source = ds;
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT);
        ProgressiveMediaSource media = new ProgressiveMediaSource.Factory(() -> ds, extractors)
                .createMediaSource(MediaItem.fromUri(Uri.parse("m11buffer://session/" + t)));
        ensureAudioEnabled();
        exo.setMediaSource(media);
        exo.setPlayWhenReady(playWhenReady);
        exo.prepare();
        diag.i(TAG, "prepare od ključnog kadra PTS " + keyPts + " (token " + t + ")");
    }

    @Override
    public void play() {
        main.post(() -> exo.setPlayWhenReady(true));
    }

    @Override
    public void pause() {
        main.post(() -> exo.setPlayWhenReady(false));
    }

    @Override
    public long currentPts() {
        return currentPts;
    }

    @Override
    public void setVolume(float volume) {
        setVolumeDirect(volume);
    }

    @Override
    public void stop() {
        main.post(() -> {
            token++;
            if (source != null) source.shutdown();
            source = null;
            firstPts = -1;
            basePts = -1;
            currentPts = -1;
            exo.stop();
            exo.clearMediaItems();
        });
    }
}
