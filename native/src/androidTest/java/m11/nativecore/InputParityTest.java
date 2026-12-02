package m11.nativecore;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import m11.core.api.Ack;
import m11.core.api.Iptv;
import m11.core.api.IptvApi;
import m11.core.api.IptvListener;
import m11.core.api.Outcome;
import m11.core.buffer.TimeshiftBuffer;
import m11.core.model.ErrorCode;
import m11.core.model.M11Config;
import m11.core.model.Notice;
import m11.core.model.NowNext;
import m11.core.model.PlaybackMode;
import m11.core.model.PlaybackStatus;
import m11.core.model.Quality;
import m11.core.model.Service;
import m11.core.model.StreamInfo;
import m11.core.platform.Diag;
import m11.core.playback.PlayerPort;
import m11.core.ts.TsPacket;

import static org.junit.Assert.*;

/**
 * FR-N02 – paritet ulaza: isti scenariji i iste provere nad Java middleware-om (IptvApi, modul :core) i nativnim
 * middleware-om (NativeIptvApi, C++). Izvršava se na emulatoru nad simulacionim serverima na hostu
 * (REST 10.0.2.2:8080, RTSP 10.0.2.2:8554), sa istim simuliranim plejerom koji čita bafer brzinom reprodukcije.
 *
 * <p>Pokretanje: {@code gradlew :native:connectedDebugAndroidTest} (serveri i emulator moraju da rade).
 */
@RunWith(Parameterized.class)
public class InputParityTest {

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> inputs() {
        return Arrays.asList(new Object[][]{{"Java"}, {"C++"}});
    }

    private final String input;
    private TestPlayer player;
    private Iptv api;
    private final Recorder rec = new Recorder();

    public InputParityTest(String input) {
        this.input = input;
    }

    @Before
    public void setUp() throws Exception {
        player = new TestPlayer();
        if (input.equals("Java")) {
            api = new IptvApi(new M11Config(), player, Diag.NONE);
        } else {
            api = new NativeIptvApi(new NativeBridge.Config(), player, player::prepareSource, Diag.NONE);
        }
        api.subscribe(rec);
        assertEquals(input + ": katalog", Outcome.SUCCESS, rec.await(api.initialize(), 8_000));
        assertTrue(input + ": servisi", rec.waitFor(() -> api.getServices().size() >= 3, 3_000));
    }

    @After
    public void tearDown() {
        player.stop();
        api.release();
    }

    private Outcome tune(String id) throws InterruptedException {
        return rec.await(api.tune(id), 10_000);
    }

    // ------------------------------------------------------------------ scenariji (isti za oba ulaza)

    @Test
    public void catalogAndEpg() throws Exception {
        List<Service> s = api.getServices();
        assertEquals(1, s.get(0).number); // FR-006.02: po broju
        assertEquals("ch1", s.get(0).id);
        assertEquals(101, s.get(0).programNumber);
        assertTrue(s.get(0).locator(Quality.MEDIUM).endsWith("/ch1/medium"));
        assertTrue(input + ": tekuća emisija", rec.waitFor(() -> api.getNowNext("ch1").now != null, 6_000));
        NowNext nn = api.getNowNext("ch1");
        assertNotNull(nn.next);
        assertFalse(nn.stale);
        long now = System.currentTimeMillis();
        // bar tekuća i sledeća emisija (broj emisija zavisi od kataloga: test kanali ili EPG katalog sa videima)
        assertTrue(api.getEpg("ch2", now - 3_600_000L, now + 24 * 3_600_000L).size() >= 2);
    }

    @Test
    public void tuneAndRapidZappingEndsOnLastRequest() throws Exception {
        assertEquals(Outcome.SUCCESS, tune("ch1"));
        PlaybackStatus st = api.getStatus();
        assertEquals("ch1", st.serviceId);
        assertEquals(PlaybackMode.LIVE, st.mode);
        assertTrue(st.videoAvailable);
        assertEquals(Quality.MEDIUM, st.selectedQuality);
        // očekivani kanal posle tri koraka napred – iz kataloga, nezavisno od broja kanala
        String expected = "ch1";
        for (int i = 0; i < 3; i++) expected = api.adjacentService(expected, +1).id;
        Ack a = api.zap(+1), b = api.zap(+1), c = api.zap(+1); // tri brza zappinga (FR-046.02/03)
        assertEquals(Outcome.CANCELLED, rec.await(a, 3_000));
        assertEquals(Outcome.CANCELLED, rec.await(b, 3_000));
        assertEquals(Outcome.SUCCESS, rec.await(c, 10_000));
        assertEquals(expected, api.getStatus().serviceId);
    }

    @Test
    public void pauseResumeDelayedAndGoLive() throws Exception {
        assertEquals(Outcome.SUCCESS, tune("ch2"));
        Thread.sleep(1_500);
        assertEquals(Outcome.SUCCESS, rec.await(api.pause(), 3_000));
        assertEquals(PlaybackMode.PAUSED, api.getStatus().mode);
        Thread.sleep(3_500);
        assertEquals(Outcome.SUCCESS, rec.await(api.resume(), 6_000));
        PlaybackStatus d = api.getStatus();
        assertEquals(PlaybackMode.DELAYED, d.mode);
        assertTrue(input + ": zaostatak " + d.lagMs, d.lagMs >= 2_500);
        assertEquals(Outcome.SUCCESS, rec.await(api.goLive(), 6_000));
        assertTrue(input + ": LIVE posle Go LIVE",
                rec.waitFor(() -> api.getStatus().mode == PlaybackMode.LIVE && api.getStatus().atLive, 3_000));
    }

    @Test
    public void qualitySwitchAndStreamInfo() throws Exception {
        assertEquals(Outcome.SUCCESS, tune("ch1"));
        Thread.sleep(1_000);
        assertEquals(Outcome.SUCCESS, rec.await(api.setQuality(Quality.HIGH), 8_000));
        assertEquals(Quality.HIGH, api.getStatus().selectedQuality); // FR-035.02
        assertNull(api.getStatus().pendingQuality);
        assertTrue(input + ": PAT/PMT", rec.waitFor(() -> {
            StreamInfo si = api.getStreamInfo();
            return si != null && si.psiState == StreamInfo.PsiState.RECEIVED && si.quality == Quality.HIGH;
        }, 6_000));
        StreamInfo si = api.getStreamInfo();
        assertEquals(Integer.valueOf(0x1000), si.pat.programs.get(101));
        assertEquals(101, si.pmt.programNumber);
        assertEquals(0x100, si.pmt.pcrPid);
        assertEquals(0x1B, si.pmt.streams.get(0).streamType);
        assertEquals(0x0F, si.pmt.streams.get(1).streamType);
        assertFalse(si.programMismatch);
        assertEquals(0, si.crcErrors);
    }

    @Test
    public void rejectionsAndNotices() throws Exception {
        Ack bad = api.tuneNumber(9); // FR-042
        assertFalse(bad.accepted);
        assertEquals(ErrorCode.INVALID_SERVICE, bad.reason);
        assertTrue(rec.waitFor(() -> rec.notices().contains(Notice.INVALID_NUMBER), 2_000));
        assertEquals(Outcome.SUCCESS, tune("ch3"));
        Ack q = api.resume(); // nije u pauzi (FR-025.01)
        assertFalse(q.accepted);
        assertEquals(ErrorCode.INVALID_STATE, q.reason);
        assertEquals(Outcome.SUCCESS, rec.await(api.pause(), 3_000));
        Ack ql = api.setQuality(Quality.LOW); // kvalitet samo u LIVE (FR-033.01)
        assertFalse(ql.accepted);
        assertTrue(rec.waitFor(() -> rec.notices().contains(Notice.QUALITY_ONLY_IN_LIVE), 2_000));
        assertEquals(Outcome.SUCCESS, rec.await(api.volumeStep(+1), 2_000));
        assertTrue(rec.waitFor(() -> api.getStatus().volume == 55, 2_000));
    }

    // ------------------------------------------------------------------ pomoćne klase

    /** Beleži događaje API-ja (nit middleware-a). */
    static final class Recorder implements IptvListener {
        private final Map<Long, Outcome> finished = new HashMap<>();
        private final List<Notice> notices = new ArrayList<>();

        interface Cond {
            boolean ok();
        }

        @Override
        public synchronized void operationFinished(long id, IptvApi.Command c, Outcome o, ErrorCode e) {
            finished.put(id, o);
            notifyAll();
        }

        @Override
        public synchronized void notice(Notice n, boolean active) {
            if (active) notices.add(n);
        }

        synchronized List<Notice> notices() {
            return new ArrayList<>(notices);
        }

        synchronized Outcome await(Ack a, long ms) throws InterruptedException {
            if (!a.accepted) return null;
            long end = System.currentTimeMillis() + ms;
            while (!finished.containsKey(a.requestId) && System.currentTimeMillis() < end) {
                wait(Math.max(1, end - System.currentTimeMillis()));
            }
            return finished.get(a.requestId);
        }

        boolean waitFor(Cond c, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) {
                if (c.ok()) return true;
                Thread.sleep(50);
            }
            return c.ok();
        }
    }

    /**
     * Simulirani player za oba ulaza: Java middleware ga poziva kroz PlayerPort.prepare (Java bafer), a nativni kroz
     * prepareSource (nativni bafer preko NativeBridge-a). Čita brzinom reprodukcije i javlja prvi kadar.
     */
    static final class TestPlayer implements PlayerPort {
        interface Source {
            int read(byte[] dst, int off, int len, long timeoutMs) throws InterruptedException;
        }

        private volatile Events events;
        private volatile long generation;
        private volatile boolean playing;
        private volatile long pts = -1;

        @Override public void setEvents(Events e) { events = e; }

        @Override
        public void prepare(long token, TimeshiftBuffer buffer, long startOffset, boolean playWhenReady) {
            TimeshiftBuffer.Reader r = buffer.openReader(startOffset);
            if (r == null) {
                events.onReadExpired(token);
                return;
            }
            start(token, (d, o, l, t) -> buffer.read(r, d, o, l, t), playWhenReady);
        }

        void prepareSource(long token, NativeIptvApi.Reader reader, long keyPts, boolean playWhenReady) {
            start(token, reader::read, playWhenReady);
        }

        private synchronized void start(long token, Source src, boolean play) {
            long gen = ++generation;
            playing = play;
            pts = -1;
            Thread t = new Thread(() -> loop(token, gen, src), "test-player");
            t.setDaemon(true);
            t.start();
        }

        private void loop(long token, long gen, Source src) {
            byte[] buf = new byte[TsPacket.SIZE * 64];
            boolean first = true;
            long startPts = -1, startWall = 0;
            try {
                while (gen == generation) {
                    if (!playing) {
                        Thread.sleep(20);
                        startPts = -1;
                        continue;
                    }
                    if (startPts >= 0 && (pts - startPts) / 90 - (System.currentTimeMillis() - startWall) > 300) {
                        Thread.sleep(20); // ne brže od reprodukcije
                        continue;
                    }
                    int n = src.read(buf, 0, buf.length, 200);
                    if (n == -2) {
                        if (gen == generation) events.onReadExpired(token);
                        return;
                    }
                    if (n < 0) return;
                    for (int o = 0; o + TsPacket.SIZE <= n; o += TsPacket.SIZE) {
                        long p = TsPacket.videoPesPts(buf, o);
                        if (p < 0) continue;
                        pts = p;
                        if (startPts < 0) {
                            startPts = p;
                            startWall = System.currentTimeMillis();
                        }
                    }
                    if (first && pts >= 0 && gen == generation) {
                        first = false;
                        events.onFirstFrame(token);
                    }
                }
            } catch (InterruptedException ignored) {
                // kraj
            }
        }

        @Override public void play() { playing = true; }
        @Override public void pause() { playing = false; }
        @Override public long currentPts() { return pts; }
        @Override public void setVolume(float volume) { }
        @Override public synchronized void stop() { generation++; pts = -1; }
    }
}
