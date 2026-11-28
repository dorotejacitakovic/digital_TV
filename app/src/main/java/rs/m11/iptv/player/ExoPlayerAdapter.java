package rs.m11.iptv.player;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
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
    private volatile long firstPts = -1;
    private volatile long currentPts = -1;
    private BufferDataSource source;

    public ExoPlayerAdapter(Context context, Diag diag) {
        this.diag = diag;
        // Mali bafer playera: brz start blizu LIVE ivice; Timeshift je u našem baferu, ne u playeru.
        DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(1_500, 4_000, 500, 1_000)
                .build();
        exo = new ExoPlayer.Builder(context).setLoadControl(load).build();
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
        // Pozicija prikaza → PTS toka (za zaostatak i prikazani kvalitet), osvežava se u glavnoj niti.
        main.post(new Runnable() {
            @Override
            public void run() {
                long fp = firstPts;
                if (fp >= 0 && exo.getPlaybackState() != Player.STATE_IDLE) {
                    currentPts = (fp + exo.getCurrentPosition() * 90L) & ((1L << 33) - 1);
                }
                main.postDelayed(this, 100);
            }
        });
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

    /** Surface koji dostavlja TIF sesija (FR-047.04). */
    public void setSurface(Surface surface) {
        main.post(() -> exo.setVideoSurface(surface));
    }

    /** Jačina iz TIF sesije (onSetStreamVolume, FR-047.06). */
    public void setVolumeDirect(float v) {
        main.post(() -> exo.setVolume(v));
    }

    @Override
    public void setEvents(Events events) {
        this.events = events;
    }

    @Override
    public void prepare(long t, TimeshiftBuffer buffer, long startOffset, boolean playWhenReady) {
        main.post(() -> {
            token = t;
            firstPts = -1;
            currentPts = -1;
            if (source != null) source.shutdown();
            TimeshiftBuffer.Reader reader = buffer.openReader(startOffset);
            if (reader == null) {
                Events e = events;
                if (e != null) e.onReadExpired(t);
                return;
            }
            final long myToken = t;
            BufferDataSource ds = new BufferDataSource(buffer, reader, pts -> {
                if (token == myToken) firstPts = pts;
            });
            source = ds;
            DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                    .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT);
            ProgressiveMediaSource media = new ProgressiveMediaSource.Factory(() -> ds, extractors)
                    .createMediaSource(MediaItem.fromUri(Uri.parse("m11buffer://session/" + t)));
            exo.setMediaSource(media);
            exo.setPlayWhenReady(playWhenReady);
            exo.prepare();
            diag.i(TAG, "prepare od pozicije " + startOffset + " (token " + t + ")");
        });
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
            currentPts = -1;
            exo.stop();
            exo.clearMediaItems();
        });
    }
}
