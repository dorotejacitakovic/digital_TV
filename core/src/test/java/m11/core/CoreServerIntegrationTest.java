package m11.core;

import m11.core.buffer.Segment;
import m11.core.buffer.TimeshiftBuffer;
import m11.core.model.Quality;
import m11.core.platform.Clock;
import m11.core.platform.Diag;
import m11.core.platform.Scheduler;
import m11.core.rtsp.RtspClient;
import m11.core.rtsp.RtspException;
import m11.core.session.MediaRoute;
import m11.core.ts.PatTable;
import m11.core.ts.PmtTable;
import m11.core.ts.PsiParser;
import m11.core.ts.TsPacket;
import m11.server.common.ChannelCatalog;
import m11.server.common.Log;
import m11.server.media.MediaGenerator;
import m11.server.rtsp.LiveClock;
import m11.server.rtsp.RtspServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integracija DTV jezgra sa simulacionim serverom (SRV-02): RTSP (MW-06) → RTP (MW-07) → bafer (MW-08)
 * i PSI parser (MW-11). Pokriva FR-007.02–04, FR-023, FR-031.03/04, FR-032, FR-038/039, FR-044/045.
 */
class CoreServerIntegrationTest {
    static final int DURATION = 20; // dovoljno dugo da audio PES-ovi imaju različita trajanja (regresija zvuka)
    private RtspServer server;
    private final List<MediaRoute> routes = new ArrayList<>();
    private Scheduler.Executor scheduler;

    static synchronized ChannelCatalog media() throws Exception {
        Log.setQuiet(true);
        Path dir = Paths.get(System.getProperty("m11.testMedia", "build/test-media"));
        if (Files.exists(dir.resolve(ChannelCatalog.FILE_NAME))) {
            ChannelCatalog c = ChannelCatalog.load(dir);
            if (c.durationSec == DURATION) return c;
        }
        String ffmpeg = System.getProperty("m11.ffmpeg", "ffmpeg");
        try {
            new ProcessBuilder(ffmpeg, "-version").start().waitFor();
        } catch (Exception e) {
            Assumptions.abort("FFmpeg nije dostupan");
        }
        return MediaGenerator.generate(dir, DURATION, 1, ffmpeg, null, false);
    }

    @BeforeEach
    void start() throws Exception {
        ChannelCatalog cat = media();
        server = new RtspServer(cat, new LiveClock(System.currentTimeMillis() - 2_000, DURATION * 1000L), 0);
        server.preload();
        server.start();
        scheduler = new Scheduler.Executor("test-timer");
    }

    @AfterEach
    void stop() {
        routes.forEach(MediaRoute::close);
        server.stop();
        scheduler.shutdown();
    }

    private MediaRoute route(long id, Quality q, RtspClient.Transport t) throws Exception {
        String url = "rtsp://127.0.0.1:" + server.port() + "/ch1/" + q.name().toLowerCase();
        MediaRoute r = new MediaRoute(id, "ch1", q, url, Clock.SYSTEM, Diag.NONE, 3_000, 3_000);
        routes.add(r);
        return r;
    }

    private static List<Long> videoPts(byte[] ts) {
        List<Long> l = new ArrayList<>();
        for (int o = 0; o + TsPacket.SIZE <= ts.length; o += TsPacket.SIZE) {
            long p = TsPacket.videoPesPts(ts, o);
            if (p >= 0) l.add(p);
        }
        return l;
    }

    private static byte[] readAll(TimeshiftBuffer b, long from) throws InterruptedException {
        TimeshiftBuffer.Reader r = b.openReader(from);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = b.read(r, buf, 0, buf.length, 0)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    @Test
    void rtspTcpRouteFeedsBufferAndOwnPsiParser() throws Exception {
        TimeshiftBuffer buffer = new TimeshiftBuffer(60_000, 256L << 20, Diag.NONE);
        AtomicReference<PatTable> pat = new AtomicReference<>();
        AtomicReference<PmtTable> pmt = new AtomicReference<>();
        PsiParser parser = new PsiParser(new PsiParser.Listener() {
            @Override public void onPat(PatTable p) { pat.set(p); }
            @Override public void onPmt(PmtTable p) { pmt.set(p); }
        });
        parser.setExpectedProgram(101);
        MediaRoute r = route(1, Quality.LOW, RtspClient.Transport.TCP_INTERLEAVED);
        buffer.reset(1, 1, Quality.LOW);
        r.addSink(buffer);
        r.addSink((route, ts, off, len) -> parser.feed(ts, off, len)); // metadata grana (TR-020)
        r.open(RtspClient.Transport.TCP_INTERLEAVED);
        Thread.sleep(2_500);
        assertNotNull(pat.get(), "PAT parsiran iz primljenog toka (HLR-038)");
        assertEquals(Integer.valueOf(0x1000), pat.get().programs.get(101));
        assertNotNull(pmt.get(), "PMT parsiran (HLR-039)");
        assertEquals(101, pmt.get().programNumber, "FR-040.02: program iz PMT = program iz PAT");
        assertEquals(0x100, pmt.get().pcrPid);
        assertEquals(0x1B, pmt.get().streams.get(0).streamType);
        assertEquals(0x0F, pmt.get().streams.get(1).streamType);
        assertEquals(0, parser.crcErrors());
        assertEquals(0, r.receiver().stats().lostPackets);
        assertTrue(buffer.window().availableMs() >= 1_000, "bafer se puni: " + buffer.window());
        assertTrue(buffer.lagMs(buffer.newestPlayable()) <= 1_200, "najnovija reproduktivna pozicija blizu LIVE");
        compareWithFfprobe(pmt.get());
    }

    /** Nezavisna provera (T2: ffprobe) – isti program, PMT PID i PCR PID kao sopstveni parser. */
    private void compareWithFfprobe(PmtTable own) throws Exception {
        Process p;
        try {
            p = new ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "program=program_num,pmt_pid,pcr_pid",
                    "-of", "compact", media().fileFor(media().channels().get(0), m11.server.common.Quality.LOW).toString())
                    .redirectErrorStream(true).start();
        } catch (Exception e) {
            return; // ffprobe nije obavezan za ovaj test
        }
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor();
        assertTrue(out.contains("program_num=" + own.programNumber), out);
        assertTrue(out.contains("pmt_pid=" + own.pmtPid), out);
        assertTrue(out.contains("pcr_pid=" + own.pcrPid), out);
    }

    @Test
    void qualitySwitchLowToHighIsSeamlessInBuffer() throws Exception {
        TimeshiftBuffer buffer = new TimeshiftBuffer(60_000, 256L << 20, Diag.NONE);
        CountDownLatch boundary = new CountDownLatch(1);
        buffer.setListener((route, q, off) -> boundary.countDown());
        MediaRoute low = route(1, Quality.LOW, RtspClient.Transport.TCP_INTERLEAVED);
        buffer.reset(1, 1, Quality.LOW);
        low.addSink(buffer);
        low.open(RtspClient.Transport.TCP_INTERLEAVED);
        Thread.sleep(2_000);

        // make-before-break: kandidat HIGH dok LOW i dalje puni bafer
        MediaRoute high = route(2, Quality.HIGH, RtspClient.Transport.TCP_INTERLEAVED);
        buffer.beginCandidate(2, Quality.HIGH);
        high.addSink(buffer);
        high.open(RtspClient.Transport.TCP_INTERLEAVED);
        long deadline = System.currentTimeMillis() + 4_000;
        while (!buffer.candidateReady() && System.currentTimeMillis() < deadline) Thread.sleep(50);
        assertTrue(buffer.candidateReady(), "kandidat spreman (FR-031.04): " + buffer.debugState());
        assertTrue(buffer.requestCommit());
        assertTrue(boundary.await(3, TimeUnit.SECONDS), "granica G upisana");
        low.close(); // stara ruta se zatvara tek posle potvrde
        Thread.sleep(1_500);

        List<Segment> segs = buffer.segments();
        assertEquals(2, segs.size());
        assertEquals(Quality.LOW, segs.get(0).quality);
        assertEquals(Quality.HIGH, segs.get(1).quality);
        byte[] all = readAll(buffer, buffer.window().oldestOffset);
        List<Long> pts = videoPts(all);
        assertTrue(pts.size() > 60);
        for (int i = 1; i < pts.size(); i++) {
            assertEquals(3600, pts.get(i) - pts.get(i - 1),
                    "FR-032.05 / odgovori t. 16: bez preskoka i ponavljanja kadra (kadar " + i + ")");
        }
        // dokaz za predaju: sadržaj bafera preko granice kvaliteta, za proveru FFmpeg-om
        Path out = Paths.get("build", "quality-switch-buffer.ts");
        Files.write(out, all);
        decodeWithFfmpeg(out);
    }

    private static void decodeWithFfmpeg(Path ts) throws Exception {
        Process p;
        try {
            p = new ProcessBuilder("ffmpeg", "-v", "error", "-i", ts.toString(), "-f", "null", "-")
                    .redirectErrorStream(true).start();
        } catch (Exception e) {
            return;
        }
        String errors = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), errors);
        assertTrue(errors.isBlank(), "FFmpeg dekodira bafer preko granice LOW→HIGH bez grešaka:\n" + errors);
    }

    @Test
    void udpRouteReceives() throws Exception {
        MediaRoute r = route(1, Quality.MEDIUM, RtspClient.Transport.UDP);
        r.open(RtspClient.Transport.UDP);
        Thread.sleep(1_500);
        assertTrue(r.receiver().stats().tsPackets > 500, r.receiver().stats().toString());
    }

    @Test
    void outageIsDetectedAndRecoveryReported() throws Exception {
        MediaRoute r = route(1, Quality.LOW, RtspClient.Transport.TCP_INTERLEAVED);
        CountDownLatch lost = new CountDownLatch(1), restored = new CountDownLatch(1);
        r.receiver().setListener(new m11.core.rtp.RtpReceiver.Listener() {
            @Override public void onReceiveLost(long id) { lost.countDown(); }
            @Override public void onReceiveRestored(long id) { restored.countDown(); }
        });
        r.open(RtspClient.Transport.TCP_INTERLEAVED);
        scheduler.scheduleRepeating(r.receiver()::checkTimeout, 250);
        Thread.sleep(800);
        server.simulateOutage("ch1", 5);
        assertTrue(lost.await(5, TimeUnit.SECONDS), "FR-044.01: prekid prijavljen posle ~3 s bez paketa");
        assertTrue(restored.await(6, TimeUnit.SECONDS), "FR-045: prijem obnovljen");
        assertTrue(r.receiver().stats().lostPackets > 0, "rupa u RTP sequence broju je izbrojana");
    }

    @Test
    void unknownLocatorFailsWithoutHanging() throws Exception {
        MediaRoute r = new MediaRoute(9, "ch9", Quality.LOW, "rtsp://127.0.0.1:" + server.port() + "/ch9/low",
                Clock.SYSTEM, Diag.NONE, 2_000, 3_000);
        routes.add(r);
        RtspException e = assertThrows(RtspException.class, () -> r.open(RtspClient.Transport.TCP_INTERLEAVED));
        assertEquals(404, e.status);
        MediaRoute dead = new MediaRoute(10, "ch1", Quality.LOW, "rtsp://127.0.0.1:1/ch1/low",
                Clock.SYSTEM, Diag.NONE, 1_000, 3_000);
        routes.add(dead);
        assertThrows(RtspException.class, () -> dead.open(RtspClient.Transport.TCP_INTERLEAVED), "server nedostupan");
    }
}
