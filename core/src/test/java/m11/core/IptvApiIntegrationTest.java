package m11.core;

import m11.core.api.Ack;
import m11.core.api.Outcome;
import m11.core.buffer.Segment;
import m11.core.model.EpgEvent;
import m11.core.model.ErrorCode;
import m11.core.model.Notice;
import m11.core.model.NowNext;
import m11.core.model.PlaybackMode;
import m11.core.model.PlaybackStatus;
import m11.core.model.Quality;
import m11.core.model.StreamInfo;
import m11.core.platform.Clock;
import m11.core.platform.Diag;
import m11.core.session.MediaRoute;
import org.junit.jupiter.api.Test;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

import static m11.core.ApiFixture.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Integracioni testovi Dela 4: IPTV API (MW-01, SC-01) + Session Manager (MW-05, SC-02) + Playback Controller
 * (MW-09, SC-03) + Stream Info (MW-12) + REST (MW-02–04), nad pravim SRV-01/SRV-02 i simuliranim playerom.
 */
class IptvApiIntegrationTest {

    @Test
    void startupLoadsCatalogAndPlaysFirstChannelLiveInMedium() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            assertEquals(3, f.api.getServices().size(), "FR-006.01");
            PlaybackStatus s = f.status();
            assertEquals("ch1", s.serviceId, "FR-006.02: najmanji broj");
            assertEquals(PlaybackMode.LIVE, s.mode, "FR-030.03");
            assertEquals(Quality.MEDIUM, s.selectedQuality, "FR-006.03 / t. 19");
            assertTrue(s.videoAvailable, "FR-047.05: video tek posle prvog kadra");
            await("prikazani kvalitet", 3_000, () -> f.status().playingQuality == Quality.MEDIUM);
            assertTrue(f.status().atLive, "LIVE unutar praga: " + f.status());
            assertEquals("LIVE", f.status().positionText());
            await("PAT/PMT", 3_000, () -> f.api.getStreamInfo() != null
                    && f.api.getStreamInfo().psiState == StreamInfo.PsiState.RECEIVED);
            StreamInfo si = f.api.getStreamInfo();
            assertEquals(101, si.pmt.programNumber, "FR-041.04");
            assertFalse(si.programMismatch, "FR-040.03: program_number = katalog");
            await("US-024: popunjenost bafera", 3_000, () -> f.api.getStreamInfo().bufferedMs > 0);
            assertTrue(f.rec.duplicates.isEmpty(), "SC-01: jedan završetak po zahtevu " + f.rec.duplicates);
        }
    }

    @Test
    void lastTvSessionClosesRouteAndAllowsAnotherTune() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            f.api.endTvSession();
            await("RTSP TEARDOWN", 3_000, () -> f.rtsp.describeSessions().isEmpty());
            assertNull(f.status().serviceId);
            assertEquals(0, f.status().bufferedMs);
            Ack tune = f.api.tune("ch2");
            f.rec.awaitOutcome(tune.requestId, Outcome.SUCCESS, 8_000);
            assertEquals("ch2", f.status().serviceId);
            assertTrue(f.status().videoAvailable);
        }
    }

    @Test
    void zappingIsCircularAndRapidCommandsEndOnLastRequest() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            long session = f.status().sessionId;
            Ack a = f.api.zap(+1), b = f.api.zap(+1), c = f.api.zap(+1); // CH+ ×3 sa kanala 1 (t. 17)
            assertTrue(a.accepted && b.accepted && c.accepted);
            f.rec.awaitOutcome(c.requestId, Outcome.SUCCESS, 8_000);
            assertEquals(Outcome.CANCELLED, f.rec.outcomes.get(a.requestId), "A07: zamenjen zahtev");
            assertEquals(Outcome.CANCELLED, f.rec.outcomes.get(b.requestId));
            assertEquals("ch1", f.status().serviceId, "1 → 2 → 3 → 1 (FR-008.02, FR-046.03)");
            assertTrue(f.status().sessionId > session);
            Ack prev = f.api.zap(-1);
            f.rec.awaitOutcome(prev.requestId, Outcome.SUCCESS, 8_000);
            assertEquals("ch3", f.status().serviceId, "FR-009.02: prethodni sa prvog je poslednji");
            assertEquals(PlaybackMode.LIVE, f.status().mode);
            assertTrue(f.rec.duplicates.isEmpty());
        }
    }

    @Test
    void directNumberEntryAndInvalidNumber() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            Ack bad = f.api.tuneNumber(9);
            assertFalse(bad.accepted);
            assertEquals(ErrorCode.INVALID_SERVICE, bad.reason);
            assertTrue(f.rec.shown.contains(Notice.INVALID_NUMBER), "FR-042.02");
            assertEquals("ch1", f.status().serviceId, "FR-042.03");
            Ack ok = f.api.tuneNumber(2);
            f.rec.awaitOutcome(ok.requestId, Outcome.SUCCESS, 8_000);
            assertEquals("ch2", f.status().serviceId, "FR-010.04");
            Ack same = f.api.tune("ch2"); // P2: bez ponovnog povezivanja
            f.rec.awaitOutcome(same.requestId, Outcome.SUCCESS, 1_000);
            assertEquals(1, f.status().sessionId > 0 ? 1 : 0);
        }
    }

    @Test
    void pauseResumeDelayedAndGoLive() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            Thread.sleep(1_000);
            Ack p = f.api.pause();
            f.rec.awaitOutcome(p.requestId, Outcome.SUCCESS, 1_000);
            assertEquals(PlaybackMode.PAUSED, f.status().mode, "FR-024.04");
            Thread.sleep(4_000);
            long lag = f.status().lagMs;
            assertTrue(lag >= 3_500 && lag <= 6_000, "FR-029.03: zaostatak raste tokom pauze: " + lag);
            assertTrue(f.status().bufferedMs >= 4_000, "FR-023.02 / FR-024.05: prijem i upis teku tokom pauze");
            Ack q = f.api.setQuality(Quality.HIGH);
            assertFalse(q.accepted, "FR-033.01");
            assertEquals(ErrorCode.INVALID_STATE, q.reason);
            assertTrue(f.rec.shown.contains(Notice.QUALITY_ONLY_IN_LIVE));
            Ack r = f.api.resume();
            f.rec.awaitOutcome(r.requestId, Outcome.SUCCESS, 2_000);
            assertEquals(PlaybackMode.DELAYED, f.status().mode, "FR-025.03");
            Thread.sleep(2_000);
            long lag2 = f.status().lagMs;
            // nastavak od ključnog kadra na/pre pozicije pauze: zaostatak može porasti najviše za jedan GOP (1 s)
            assertTrue(lag2 >= lag - 500 && lag2 <= lag + 2_000, "DELAYED: nastavak od pozicije pauze " + lag + " → " + lag2);
            Thread.sleep(2_000);
            long lag3 = f.status().lagMs;
            assertTrue(Math.abs(lag3 - lag2) <= 600, "DELAYED: zaostatak konstantan tokom reprodukcije " + lag2 + " → " + lag3);
            assertEquals(PlaybackMode.DELAYED, f.status().mode, "ne prelazi sam u LIVE (problem 3)");
            assertFalse(f.api.setQuality(Quality.HIGH).accepted, "FR-033.02");
            Ack g = f.api.goLive();
            f.rec.awaitOutcome(g.requestId, Outcome.SUCCESS, 3_000);
            assertEquals(PlaybackMode.LIVE, f.status().mode, "FR-027.03");
            await("LIVE prag", 2_000, () -> f.status().atLive);
            assertTrue(f.status().bufferedMs >= 4_000, "FR-027.04 (P1): bafer sačuvan pri Go LIVE");
        }
    }

    @Test
    void resumeFromOverwrittenPauseStartsAtOldestWithNotice() throws Exception {
        try (ApiFixture f = new ApiFixture(c -> c.bufferCapacityMs = 3_000, null).started()) {
            Thread.sleep(500);
            f.rec.awaitOutcome(f.api.pause().requestId, Outcome.SUCCESS, 1_000);
            Thread.sleep(2_000);
            f.player.simulateReadAheadExpired(); // ExoPlayer u pauzi: učitani deo prepisan (problem 1)
            Thread.sleep(300);
            assertEquals(PlaybackMode.PAUSED, f.status().mode, "pauza ostaje pauza, bez ponovne pripreme");
            int prepares = f.player.prepares;
            Thread.sleep(3_500);
            assertEquals(prepares, f.player.prepares, "nema petlje ponovnih priprema tokom pauze");
            assertTrue(f.status().lagMs >= 1_900, "u pauzi posle prepisivanja zaostatak = raspoloživi interval: " + f.status().lagMs);
            Ack r = f.api.resume();
            f.rec.awaitOutcome(r.requestId, Outcome.SUCCESS, 3_000);
            assertTrue(f.rec.shown.contains(Notice.PAUSE_POSITION_EXPIRED), "FR-026.03");
            assertEquals(PlaybackMode.DELAYED, f.status().mode);
            await("zaostatak ≤ kapacitet", 2_000, () -> f.status().lagMs <= 3_500);
            long t0 = f.player.currentPts();
            Thread.sleep(1_000);
            assertTrue(f.player.currentPts() > t0, "reprodukcija teče posle nastavka (nije zamrznuta)");
        }
    }

    @Test
    void qualityChangeInLiveKeepsBufferAndAppliesGlobally() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            Thread.sleep(1_500);
            Ack q = f.api.setQuality(Quality.HIGH);
            assertTrue(q.accepted, q.toString());
            assertEquals(Quality.HIGH, f.status().pendingQuality, "t. 15: promena u toku");
            assertEquals(Quality.MEDIUM, f.status().selectedQuality, "HIGH se ne prikazuje kao aktivan pre potvrde");
            f.rec.awaitOutcome(q.requestId, Outcome.SUCCESS, 6_000);
            assertEquals(Quality.HIGH, f.status().selectedQuality, "FR-031.05, FR-035.02");
            List<Segment> segs = f.api.buffer().segments();
            assertEquals(Quality.MEDIUM, segs.get(0).quality, "FR-032.01/03: stari sadržaj sačuvan u svom kvalitetu");
            assertEquals(Quality.HIGH, segs.get(segs.size() - 1).quality);
            await("prikazani kvalitet prelazi granicu", 4_000, () -> f.status().playingQuality == Quality.HIGH); // FR-034.02
            Ack same = f.api.setQuality(Quality.HIGH);
            f.rec.awaitOutcome(same.requestId, Outcome.SUCCESS, 1_000); // FR-031.06 (P2)
            Ack z = f.api.zap(+1);
            f.rec.awaitOutcome(z.requestId, Outcome.SUCCESS, 8_000);
            assertEquals(Quality.HIGH, f.status().selectedQuality, "FR-036: globalni kvalitet za novi servis");
            await("novi servis u HIGH", 3_000, () -> f.status().playingQuality == Quality.HIGH);
            assertEquals(1, f.api.buffer().segments().size(), "FR-030.01: bafer prethodnog servisa obrisan");
        }
    }

    @Test
    void failedQualityChangeKeepsPreviousDeliveryAndBuffer() throws Exception {
        final int[] rtspPort = new int[1];
        try (ApiFixture f = new ApiFixture(null, (id, s, q) -> {
            String url = q == Quality.HIGH ? "rtsp://127.0.0.1:" + rtspPort[0] + "/" + s.id + "/nepostoji" : s.locator(q);
            return new MediaRoute(id, s.id, q, url, Clock.SYSTEM, Diag.NONE, 3_000, 3_000);
        })) {
            rtspPort[0] = f.rtsp.port();
            f.started();
            Thread.sleep(1_000);
            long before = f.api.buffer().window().writeOffset;
            Ack q = f.api.setQuality(Quality.HIGH);
            f.rec.awaitOutcome(q.requestId, Outcome.FAILED, 6_000);
            assertTrue(f.rec.shown.contains(Notice.QUALITY_CHANGE_FAILED), "FR-037.04");
            assertEquals(Quality.MEDIUM, f.status().selectedQuality, "FR-037.01");
            assertEquals(1, f.api.buffer().segments().size(), "FR-037.03");
            Thread.sleep(500);
            assertTrue(f.api.buffer().window().writeOffset > before, "FR-037.02: prethodna isporuka teče");
            assertEquals(PlaybackMode.LIVE, f.status().mode);
        }
    }

    @Test
    void serviceChangeHasPriorityAndBlocksPauseAndQuality() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            Thread.sleep(500);
            Ack q = f.api.setQuality(Quality.LOW);
            assertTrue(q.accepted);
            Ack p = f.api.pause();
            assertFalse(p.accepted, "FR-033.03: Pause tokom promene kvaliteta");
            Ack t = f.api.tune("ch3");
            assertTrue(t.accepted);
            assertEquals(Outcome.CANCELLED, waitFor(f, q.requestId), "FR-046.01: promena servisa otkazuje kvalitet");
            Ack p2 = f.api.pause();
            assertFalse(p2.accepted, "FR-046.05 (P3)");
            assertEquals(ErrorCode.BUSY, p2.reason);
            assertTrue(f.rec.shown.contains(Notice.WAIT_FOR_CHANNEL_CHANGE));
            assertFalse(f.api.setQuality(Quality.HIGH).accepted, "FR-046.06 (P3)");
            f.rec.awaitOutcome(t.requestId, Outcome.SUCCESS, 8_000);
            assertEquals("ch3", f.status().serviceId);
            assertEquals(Quality.MEDIUM, f.status().selectedQuality, "otkazana promena ne menja globalni kvalitet");
            assertTrue(f.rec.duplicates.isEmpty());
        }
    }

    private static Outcome waitFor(ApiFixture f, long id) throws InterruptedException {
        await("ishod #" + id, 5_000, () -> f.rec.outcomes.containsKey(id));
        return f.rec.outcomes.get(id);
    }

    @Test
    void outageShowsNoSignalAndRecoversAutomatically() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            Thread.sleep(1_000);
            f.rtsp.simulateOutage("ch1", 6);
            await("NO_SIGNAL", 5_000, () -> f.rec.active.contains(Notice.NO_SIGNAL)); // FR-044.01
            assertTrue(f.status().signalLost);
            Ack q = f.api.setQuality(Quality.HIGH);
            assertFalse(q.accepted, "promena kvaliteta bez signala se odbija");
            await("obnova", 15_000, () -> !f.rec.active.contains(Notice.NO_SIGNAL)); // FR-044.02, FR-045.01
            assertFalse(f.status().signalLost);
            await("reprodukcija nastavljena", 5_000, () -> f.status().mode == PlaybackMode.LIVE && f.status().videoAvailable);
            long w = f.api.buffer().window().writeOffset;
            Thread.sleep(500);
            assertTrue(f.api.buffer().window().writeOffset > w, "FR-045.02: upis se nastavlja");
        }
    }

    @Test
    void restUnavailableKeepsPlaybackAndRetriesCatalog() throws Exception {
        try (ApiFixture f = new ApiFixture()) {
            get("http://127.0.0.1:" + f.rest.port() + "/admin/fail?seconds=2");
            Ack init = f.api.initialize();
            f.rec.awaitOutcome(init.requestId, Outcome.FAILED, 5_000);
            assertTrue(f.rec.shown.contains(Notice.REST_UNAVAILABLE), "FR-043.01");
            await("automatski ponovni pokušaj (t. 19)", 6_000, () -> f.api.getServices().size() == 3);
            await("REST obaveštenje uklonjeno", 2_000, () -> !f.rec.active.contains(Notice.REST_UNAVAILABLE));
            Ack t = f.api.tuneDefault();
            f.rec.awaitOutcome(t.requestId, Outcome.SUCCESS, 8_000);
            get("http://127.0.0.1:" + f.rest.port() + "/admin/fail?seconds=5");
            Ack r = f.api.refreshServices();
            f.rec.awaitOutcome(r.requestId, Outcome.FAILED, 5_000);
            assertEquals(3, f.api.getServices().size(), "FR-043.02: postojeći podaci ostaju");
            assertEquals(PlaybackMode.LIVE, f.status().mode, "FR-043.03: reprodukcija se nastavlja");
        }
    }

    private static void get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.getResponseCode();
        c.disconnect();
    }

    @Test
    void volumeAndMute() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            assertEquals(50, f.status().volume, "t. 21: početno 50");
            f.api.setVolume(95);
            f.api.volumeStep(+1);
            await("jačina", 1_000, () -> f.status().volume == 100);
            f.api.volumeStep(+1);
            assertEquals(100, f.status().volume, "FR-014.02: maksimum");
            f.api.volumeStep(-1);
            await("jačina 95", 1_000, () -> f.status().volume == 95);
            assertEquals(0.95f, f.player.volume, 0.001, "FR-015.01");
            f.api.toggleMute();
            await("mute", 1_000, () -> f.status().muted);
            assertEquals(0f, f.player.volume, "FR-017.02");
            assertEquals(95, f.status().volume, "FR-017.01: podešena jačina sačuvana");
            f.api.toggleMute();
            await("unmute", 1_000, () -> !f.status().muted);
            assertEquals(0.95f, f.player.volume, 0.001, "FR-018.01");
            f.api.setMuted(true);
            f.api.volumeStep(+1);
            await("+ tokom mute", 1_000, () -> !f.status().muted && f.status().volume == 100);
            f.api.setVolume(3);
            f.api.volumeStep(-1);
            await("minimum", 1_000, () -> f.status().volume == 0); // FR-015.02
        }
    }

    @Test
    void epgNowNextAndOrdering() throws Exception {
        try (ApiFixture f = new ApiFixture().started()) {
            await("EPG", 3_000, () -> f.api.getNowNext("ch1").now != null);
            NowNext nn = f.api.getNowNext("ch1");
            long now = System.currentTimeMillis();
            assertTrue(nn.now.isOnAir(now), "FR-022.01");
            assertNotNull(nn.next, "FR-022.02");
            assertTrue(nn.next.startUtcMs >= nn.now.endUtcMs);
            List<EpgEvent> ev = f.api.getEpg("ch2", now, now + 6 * 3600_000L);
            assertTrue(ev.size() > 3);
            for (int i = 1; i < ev.size(); i++) {
                assertTrue(ev.get(i).startUtcMs >= ev.get(i - 1).startUtcMs, "FR-020.05");
            }
            assertTrue(ev.stream().allMatch(e -> e.description != null && !e.description.isBlank()), "FR-005.05: opis svake emisije");
        }
    }
}
