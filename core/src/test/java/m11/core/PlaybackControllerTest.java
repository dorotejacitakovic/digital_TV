package m11.core;

import m11.core.buffer.TimeshiftBuffer;
import m11.core.model.Quality;
import m11.core.platform.Diag;
import m11.core.playback.PlaybackController;
import m11.core.playback.PlayerPort;
import m11.core.ts.TsPacket;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MW-09 Playback Controller (SC-03) bez servera: priprema koja je prepisana pre prvog kadra mora se ponoviti, a
 * operacija koja čeka prvi kadar (nastavak, start sesije) mora dobiti ishod (FR-025/026).
 */
class PlaybackControllerTest {

    /** Player koji samo beleži pripreme; test sam javlja prvi kadar ili EXPIRED. */
    static final class StubPlayer implements PlayerPort {
        long lastToken = -1, lastOffset = -1, pts = -1;
        int prepares;

        @Override public void setEvents(Events events) { }
        @Override public void prepare(long token, TimeshiftBuffer buffer, long startOffset, boolean playWhenReady) {
            prepares++;
            lastToken = token;
            lastOffset = startOffset;
        }
        @Override public void play() { }
        @Override public void pause() { }
        @Override public long currentPts() { return pts; }
        @Override public void setVolume(float volume) { }
        @Override public void stop() { }
    }

    static void write(TimeshiftBuffer b, byte[] ts) {
        for (int o = 0; o < ts.length; o += 7 * TsPacket.SIZE) {
            b.onTs(1, ts, o, Math.min(7 * TsPacket.SIZE, ts.length - o));
        }
    }

    @Test
    void resumeAfterOverwrittenPauseRetriesWhenStartIsOverwrittenBeforeFirstFrame() {
        TimeshiftBuffer buffer = new TimeshiftBuffer(3_000, 512L << 20, Diag.NONE);
        buffer.reset(1, 1, Quality.LOW);
        SynthTs s = new SynthTs();
        write(buffer, s.stream(0, 50, 3)); // 2 s
        StubPlayer player = new StubPlayer();
        PlaybackController pc = new PlaybackController(buffer, player, Diag.NONE, 2_000, 50);

        AtomicReference<Boolean> started = new AtomicReference<>();
        assertTrue(pc.startLive((ok, err) -> started.set(ok)));
        pc.onFirstFrame(player.lastToken);
        assertEquals(Boolean.TRUE, started.get());
        assertEquals(PlaybackController.State.LIVE, pc.state());

        player.pts = 90_000 + 40 * 3_600; // prikazuje se kadar 40
        pc.pause((ok, err) -> { });
        assertEquals(PlaybackController.State.PAUSED, pc.state());
        write(buffer, s.stream(50, 150, 3)); // još 6 s: pozicija pauze je prepisana (kapacitet 3 s)

        AtomicReference<Boolean> resumed = new AtomicReference<>();
        pc.resume((ok, err) -> resumed.set(ok)); // FR-026.02: od najstarijeg dela
        assertEquals(2, player.prepares);
        write(buffer, s.stream(200, 50, 3)); // i najstariji deo je prepisan pre prvog kadra
        pc.onReadExpired(player.lastToken);
        assertEquals(3, player.prepares, "priprema se ponavlja od nove najstarije pozicije");
        assertEquals(buffer.oldestPlayable(), player.lastOffset);
        assertNull(resumed.get(), "nastavak još čeka prvi kadar");
        pc.onFirstFrame(player.lastToken);
        assertEquals(Boolean.TRUE, resumed.get(), "nastavak dobija ishod");
        assertEquals(PlaybackController.State.DELAYED, pc.state());
    }

    @Test
    void liveStartOverwrittenBeforeFirstFrameRetriesFromNewest() {
        TimeshiftBuffer buffer = new TimeshiftBuffer(3_000, 512L << 20, Diag.NONE);
        buffer.reset(1, 1, Quality.LOW);
        SynthTs s = new SynthTs();
        write(buffer, s.stream(0, 50, 3));
        StubPlayer player = new StubPlayer();
        PlaybackController pc = new PlaybackController(buffer, player, Diag.NONE, 2_000, 50);
        AtomicReference<Boolean> started = new AtomicReference<>();
        assertTrue(pc.startLive((ok, err) -> started.set(ok)));
        write(buffer, s.stream(50, 150, 3));
        pc.onReadExpired(player.lastToken);
        assertEquals(2, player.prepares);
        assertEquals(buffer.newestPlayable(), player.lastOffset, "LIVE se ponavlja od najnovije pozicije");
        pc.onFirstFrame(player.lastToken);
        assertEquals(Boolean.TRUE, started.get());
        assertEquals(PlaybackController.State.LIVE, pc.state());
    }

    @Test
    void readAheadExpiredWhilePausedStillWaitsForResume() {
        TimeshiftBuffer buffer = new TimeshiftBuffer(3_000, 512L << 20, Diag.NONE);
        buffer.reset(1, 1, Quality.LOW);
        SynthTs s = new SynthTs();
        write(buffer, s.stream(0, 50, 3));
        StubPlayer player = new StubPlayer();
        PlaybackController pc = new PlaybackController(buffer, player, Diag.NONE, 2_000, 50);
        pc.startLive((ok, err) -> { });
        pc.onFirstFrame(player.lastToken);
        player.pts = 90_000 + 40 * 3_600;
        pc.pause((ok, err) -> { });
        pc.onReadExpired(player.lastToken); // player je u pauzi čitao unapred (postojeće ponašanje ostaje)
        assertEquals(1, player.prepares);
        assertEquals(PlaybackController.State.PAUSED, pc.state());
    }
}
