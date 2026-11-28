package m11.core;

import m11.core.api.Ack;
import m11.core.api.IptvApi;
import m11.core.api.IptvListener;
import m11.core.api.Outcome;
import m11.core.model.ErrorCode;
import m11.core.model.M11Config;
import m11.core.model.Notice;
import m11.core.model.PlaybackStatus;
import m11.core.platform.Clock;
import m11.core.platform.Diag;
import m11.core.platform.Http;
import m11.core.session.SessionManager;
import m11.server.common.ChannelCatalog;
import m11.server.common.Log;
import m11.server.media.MediaGenerator;
import m11.server.rest.RestServer;
import m11.server.rtsp.LiveClock;
import m11.server.rtsp.RtspServer;
import org.junit.jupiter.api.Assumptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Pravi SRV-01 (REST) i SRV-02 (RTSP) sa 3 kanala + IPTV API sa simuliranim playerom. */
final class ApiFixture implements AutoCloseable {
    static final int DURATION = 20;

    final RtspServer rtsp;
    final RestServer rest;
    final FakePlayer player = new FakePlayer();
    final IptvApi api;
    final M11Config cfg;
    final Recorder rec = new Recorder();

    static synchronized ChannelCatalog media() throws Exception {
        Log.setQuiet(true);
        Path dir = Paths.get(System.getProperty("m11.testMedia", "build/test-media") + "-3ch");
        if (Files.exists(dir.resolve(ChannelCatalog.FILE_NAME))) {
            ChannelCatalog c = ChannelCatalog.load(dir);
            if (c.durationSec == DURATION && c.channels().size() == 3) return c;
        }
        String ffmpeg = System.getProperty("m11.ffmpeg", "ffmpeg");
        try {
            new ProcessBuilder(ffmpeg, "-version").start().waitFor();
        } catch (Exception e) {
            Assumptions.abort("FFmpeg nije dostupan");
        }
        return MediaGenerator.generate(dir, DURATION, 3, ffmpeg, null, false);
    }

    ApiFixture(java.util.function.Consumer<M11Config> tweak, SessionManager.RouteFactory routes) throws Exception {
        ChannelCatalog cat = media();
        rtsp = new RtspServer(cat, new LiveClock(System.currentTimeMillis(), DURATION * 1000L), 0);
        rtsp.preload();
        rtsp.start();
        rest = new RestServer(cat, 0, "rtsp://127.0.0.1:" + rtsp.port());
        rest.start();
        cfg = new M11Config();
        cfg.restBaseUrl = "http://127.0.0.1:" + rest.port();
        cfg.retryFastMs = 1_000;
        cfg.catalogRetryMs = 1_000;
        cfg.statusTickMs = 250;
        if (tweak != null) tweak.accept(cfg);
        Diag diag = "true".equals(System.getProperty("m11.verbose")) ? Diag.STDOUT : Diag.NONE;
        api = new IptvApi(cfg, player, diag, Clock.SYSTEM, Http.URL_CONNECTION, routes);
        api.subscribe(rec);
    }

    ApiFixture() throws Exception {
        this(null, null);
    }

    /** initialize + tuneDefault, čeka LIVE sa prvim kadrom. */
    ApiFixture started() throws Exception {
        Ack a = api.initialize();
        assertTrue(a.accepted);
        rec.awaitOutcome(a.requestId, Outcome.SUCCESS, 5_000);
        Ack t = api.tuneDefault();
        assertTrue(t.accepted, t.toString());
        rec.awaitOutcome(t.requestId, Outcome.SUCCESS, 8_000);
        return this;
    }

    static void await(String what, long timeoutMs, BooleanSupplier cond) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMs;
        while (!cond.getAsBoolean()) {
            if (System.currentTimeMillis() > end) fail("isteklo čekanje: " + what);
            Thread.sleep(20);
        }
    }

    PlaybackStatus status() {
        return api.getStatus();
    }

    @Override
    public void close() {
        api.release();
        rest.stop();
        rtsp.stop();
    }

    static final class Recorder implements IptvListener {
        final Map<Long, Outcome> outcomes = new ConcurrentHashMap<>();
        final Map<Long, ErrorCode> errors = new ConcurrentHashMap<>();
        final List<Notice> shown = new CopyOnWriteArrayList<>();
        final List<Notice> active = new CopyOnWriteArrayList<>();
        final List<String> duplicates = new CopyOnWriteArrayList<>();

        @Override
        public void operationFinished(long id, IptvApi.Command c, Outcome o, ErrorCode e) {
            if (outcomes.putIfAbsent(id, o) != null) duplicates.add("#" + id + " " + c); // SC-01: tačno jednom
            if (e != null) errors.put(id, e);
        }

        @Override
        public void notice(Notice n, boolean on) {
            if (on) {
                shown.add(n);
                if (n.persistent) active.add(n);
            } else {
                active.remove(n);
            }
        }

        void awaitOutcome(long id, Outcome expected, long timeoutMs) throws InterruptedException {
            await("ishod zahteva #" + id, timeoutMs, () -> outcomes.containsKey(id));
            assertEquals(expected, outcomes.get(id), "ishod #" + id + " greška " + errors.get(id));
        }
    }
}
