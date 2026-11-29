package m11.server;

import m11.server.common.ChannelCatalog;
import m11.server.media.Ts;
import m11.server.rtsp.LiveClock;
import m11.server.rtsp.RtspServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Integracioni testovi SRV-02 (HLR-001–003, FR-001.01–003.04, FR-002.04, TR-013, TR-014). */
class RtspServerTest {
    private RtspServer server;

    private RtspServer start(long epochMs) throws Exception {
        ChannelCatalog cat = TestMedia.get();
        server = new RtspServer(cat, new LiveClock(epochMs, cat.durationSec * 1000L), 0);
        server.preload();
        server.start();
        return server;
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop();
    }

    private String url(String path) {
        return "rtsp://127.0.0.1:" + server.port() + "/" + path;
    }

    private RtspTestClient playTcp(String path) throws Exception {
        RtspTestClient c = new RtspTestClient(server.port());
        assertEquals(200, c.request("OPTIONS", url(path)).code);
        RtspTestClient.Response d = c.request("DESCRIBE", url(path), "Accept: application/sdp");
        assertEquals(200, d.code);
        assertTrue(d.body.contains("a=rtpmap:33 MP2T/90000"), "SDP mora opisati MP2T");
        RtspTestClient.Response s = c.request("SETUP", url(path) + "/track0", "Transport: RTP/AVP/TCP;unicast;interleaved=0-1");
        assertEquals(200, s.code);
        assertNotNull(c.session);
        assertEquals(200, c.request("PLAY", url(path), "Range: npt=now-").code);
        return c;
    }

    @Test
    void tcpInterleavedDeliversContinuousSptsFromKeyframe() throws Exception {
        start(System.currentTimeMillis() - 3_000);
        try (RtspTestClient c = playTcp("ch1/medium")) {
            c.receive(2_000);
            assertTrue(c.rtp.size() > 50, "premalo RTP paketa: " + c.rtp.size());
            for (int i = 0; i < c.rtp.size(); i++) {
                byte[] p = c.rtp.get(i);
                assertEquals(0x80, p[0] & 0xC0, "RTP verzija 2");
                assertEquals(33, p[1] & 0x7F, "payload type 33 (MP2T)");
                assertEquals(0, (p.length - 12) % Ts.PACKET, "RTP payload je ceo broj TS paketa");
                if (i > 0) assertEquals((TsCheck.seq(c.rtp.get(i - 1)) + 1) & 0xFFFF, TsCheck.seq(p), "RTP seq kontinuitet");
            }
            byte[] ts = TsCheck.tsFromRtp(c.rtp);
            assertEquals(0, Ts.pid(ts, 0), "prvi paket je PAT");
            assertEquals(0x1000, Ts.pid(ts, Ts.PACKET), "drugi paket je PMT");
            assertTrue(Ts.randomAccess(ts, 2 * Ts.PACKET), "isporuka počinje ključnim kadrom");
            int[] cc = new int[8192];
            java.util.Arrays.fill(cc, -1);
            long lastPcr = -1;
            for (int o = 0; o < ts.length; o += Ts.PACKET) {
                assertEquals(0x47, ts[o] & 0xFF);
                int pid = Ts.pid(ts, o);
                if (Ts.hasPayload(ts, o)) {
                    if (cc[pid] >= 0) assertEquals((cc[pid] + 1) & 0xF, Ts.cc(ts, o), "CC kontinuitet PID " + pid);
                    cc[pid] = Ts.cc(ts, o);
                }
                if (Ts.hasPcr(ts, o)) {
                    long pcr = Ts.pcrBase(ts, o);
                    assertTrue(pcr > lastPcr, "PCR monoton");
                    lastPcr = pcr;
                }
            }
            assertEquals(200, c.request("TEARDOWN", url("ch1/medium")).code);
        }
        Thread.sleep(200);
        assertTrue(server.describeSessions().isEmpty(), "TEARDOWN oslobađa sesiju (FR-003.04)");
    }

    @Test
    void loopWrapKeepsTimestampsMonotonic() throws Exception {
        long d = TestMedia.DURATION * 1000L;
        start(System.currentTimeMillis() - (d - 1_200)); // ~1,2 s pre kraja fajla
        try (RtspTestClient c = playTcp("ch1/low")) {
            c.receive(3_000);
            byte[] ts = TsCheck.tsFromRtp(c.rtp);
            List<Long> videoPts = new ArrayList<>();
            for (int o = 0; o < ts.length; o += Ts.PACKET) {
                if (Ts.pid(ts, o) == 0x100) {
                    int at = Ts.pesPtsIndex(ts, o);
                    if (at >= 0) videoPts.add(Ts.readTimestamp(ts, at));
                }
            }
            assertTrue(videoPts.size() > 40, "dovoljno video kadrova preko granice petlje");
            for (int i = 1; i < videoPts.size(); i++) {
                assertEquals(3600, videoPts.get(i) - videoPts.get(i - 1), "video PTS korak 40 ms i preko granice petlje");
            }
        }
    }

    /** Vremena audio okvira (s) iz TS-a, nezavisno preko ffprobe-a; null ako ffprobe nije dostupan. */
    private static List<Double> audioFrameTimes(byte[] ts) throws Exception {
        java.nio.file.Path f = java.nio.file.Files.createTempFile("m11-audio", ".ts");
        java.nio.file.Files.write(f, ts);
        try {
            Process p = new ProcessBuilder("ffprobe", "-v", "error", "-select_streams", "a", "-show_entries",
                    "packet=pts_time", "-of", "csv=p=0", f.toString()).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            p.waitFor();
            List<Double> t = new ArrayList<>();
            for (String line : out.split("\\R")) {
                line = line.replace(",", "").trim();
                if (!line.isEmpty()) t.add(Double.parseDouble(line));
            }
            return t;
        } catch (java.io.IOException e) {
            return null;
        } finally {
            java.nio.file.Files.deleteIfExists(f);
        }
    }

    @Test
    void audioIsContinuousWithoutDroppedFrames() throws Exception {
        start(System.currentTimeMillis() - 3_000); // prozor 3–11 s: bez prelaza petlje (petlja 20 s)
        try (RtspTestClient c = playTcp("ch1/medium")) {
            c.receive(8_000);
            List<Double> t = audioFrameTimes(TsCheck.tsFromRtp(c.rtp));
            org.junit.jupiter.api.Assumptions.assumeTrue(t != null, "ffprobe nije dostupan");
            assertTrue(t.size() > 100, "audio okviri primljeni: " + t.size());
            for (int i = 1; i < t.size(); i++) {
                double d = (t.get(i) - t.get(i - 1)) * 1000;
                assertTrue(d > 15 && d < 25, "AAC okvir " + i + ": korak " + d + " ms (očekivano 21,3 ms, bez rupa)");
            }
        }
    }

    @Test
    void audioAcrossLoopWrapHasNoOverlapAndOnlyOneShortGap() throws Exception {
        long d = TestMedia.DURATION * 1000L;
        start(System.currentTimeMillis() - (d - 1_500));
        try (RtspTestClient c = playTcp("ch1/low")) {
            c.receive(3_500);
            List<Double> t = audioFrameTimes(TsCheck.tsFromRtp(c.rtp));
            org.junit.jupiter.api.Assumptions.assumeTrue(t != null, "ffprobe nije dostupan");
            int gaps = 0;
            for (int i = 1; i < t.size(); i++) {
                double step = (t.get(i) - t.get(i - 1)) * 1000;
                assertTrue(step > 15, "bez preklapanja zvuka na prelazu petlje (korak " + step + " ms)");
                if (step >= 25) {
                    gaps++;
                    assertTrue(step < 450, "pauza na prelazu petlje kraća od 0,45 s: " + step);
                }
            }
            assertTrue(gaps <= 1, "najviše jedna pauza (prelaz petlje), dobijeno " + gaps);
        }
    }

    @Test
    void allQualitiesStartAtSameProgramPosition() throws Exception {
        start(System.currentTimeMillis() - 4_300);
        long[] firstPts = new long[2];
        String[] q = {"ch1/low", "ch1/high"};
        RtspTestClient a = playTcp(q[0]);
        RtspTestClient b = playTcp(q[1]);
        try {
            a.receive(600);
            b.receive(600);
            RtspTestClient[] cs = {a, b};
            for (int k = 0; k < 2; k++) {
                byte[] ts = TsCheck.tsFromRtp(cs[k].rtp);
                for (int o = 0; o < ts.length; o += Ts.PACKET) {
                    if (Ts.pid(ts, o) == 0x100 && Ts.pesPtsIndex(ts, o) >= 0) {
                        firstPts[k] = Ts.readTimestamp(ts, Ts.pesPtsIndex(ts, o));
                        break;
                    }
                }
            }
        } finally {
            a.close();
            b.close();
        }
        assertEquals(firstPts[0], firstPts[1], "LOW i HIGH počinju istim ključnim kadrom (FR-002.04)");
    }

    @Test
    void udpTransportDelivers() throws Exception {
        start(System.currentTimeMillis());
        try (DatagramSocket udp = new DatagramSocket(); RtspTestClient c = new RtspTestClient(server.port())) {
            udp.setSoTimeout(3000);
            int port = udp.getLocalPort();
            assertEquals(200, c.request("SETUP", url("ch1/high") + "/track0",
                    "Transport: RTP/AVP;unicast;client_port=" + port + "-" + (port + 1)).code);
            assertEquals(200, c.request("PLAY", url("ch1/high")).code);
            byte[] buf = new byte[2048];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            udp.receive(p);
            assertEquals(0, (p.getLength() - 12) % Ts.PACKET, "RTP payload je ceo broj TS paketa");
            assertTrue(p.getLength() <= 12 + 7 * Ts.PACKET);
            assertEquals(33, buf[1] & 0x7F);
            assertEquals(200, c.request("TEARDOWN", url("ch1/high")).code);
        }
    }

    @Test
    void outageStopsDeliveryAndSequenceGapIsVisible() throws Exception {
        start(System.currentTimeMillis());
        try (DatagramSocket udp = new DatagramSocket(); RtspTestClient c = new RtspTestClient(server.port())) {
            int port = udp.getLocalPort();
            c.request("SETUP", url("ch1/low") + "/track0", "Transport: RTP/AVP;unicast;client_port=" + port + "-" + (port + 1));
            c.request("PLAY", url("ch1/low"));
            byte[] buf = new byte[2048];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            udp.setSoTimeout(3000);
            udp.receive(p);
            server.simulateOutage("ch1", 2);
            Thread.sleep(100);
            // isprazni pakete poslate pre prekida
            udp.setSoTimeout(300);
            int lastSeq = -1;
            try {
                while (true) {
                    udp.receive(p);
                    lastSeq = TsCheck.seq(buf);
                }
            } catch (SocketTimeoutException expected) {
                // tokom prekida nema paketa
            }
            udp.setSoTimeout(4000);
            udp.receive(p);
            int resumed = TsCheck.seq(buf);
            assertTrue(((resumed - lastSeq) & 0xFFFF) > 10, "posle prekida vidljiva rupa u RTP seq");
        }
    }

    @Test
    void invalidRequestsAreRejected() throws Exception {
        start(System.currentTimeMillis());
        try (RtspTestClient c = new RtspTestClient(server.port())) {
            assertEquals(404, c.request("DESCRIBE", url("ch9/low")).code);
            assertEquals(404, c.request("DESCRIBE", url("ch1/ultra")).code);
            assertEquals(454, c.request("PLAY", url("ch1/low"), "Session: NEPOSTOJI").code);
            c.session = null;
            assertEquals(455, c.request("PAUSE", url("ch1/low")).code, "RTSP PAUSE se ne koristi (D10)");
        }
    }
}
