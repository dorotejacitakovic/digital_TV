package m11.core;

import m11.core.buffer.BufferWindow;
import m11.core.buffer.Segment;
import m11.core.buffer.TimeshiftBuffer;
import m11.core.model.Quality;
import m11.core.platform.Diag;
import m11.core.ts.TsPacket;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Jedinični testovi MW-08 (HLR-023, HLR-026, HLR-030, HLR-032; TR-010, TR-011; NFR-005, NFR-010). */
class TimeshiftBufferTest {

    static TimeshiftBuffer buffer(long capacityMs) {
        return new TimeshiftBuffer(capacityMs, 512L << 20, Diag.NONE);
    }

    static void write(TimeshiftBuffer b, long route, byte[] ts) {
        // u delovima kao RTP (7 TS paketa)
        for (int o = 0; o < ts.length; o += 7 * TsPacket.SIZE) {
            b.onTs(route, ts, o, Math.min(7 * TsPacket.SIZE, ts.length - o));
        }
    }

    static byte[] readAll(TimeshiftBuffer b, TimeshiftBuffer.Reader r) throws InterruptedException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[10_000];
        int n;
        while ((n = b.read(r, buf, 0, buf.length, 0)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    static List<Long> videoPts(byte[] ts) {
        List<Long> l = new ArrayList<>();
        for (int o = 0; o + TsPacket.SIZE <= ts.length; o += TsPacket.SIZE) {
            long p = TsPacket.videoPesPts(ts, o);
            if (p >= 0) l.add(p);
        }
        return l;
    }

    @Test
    void capacityIsMediaTimeIndependentOfBitrate() {
        for (int packetsPerFrame : new int[]{3, 30}) { // ~0,7 Mb/s i ~7 Mb/s
            TimeshiftBuffer b = buffer(3_000);
            b.reset(1, 1, Quality.LOW);
            write(b, 1, new SynthTs().stream(0, 250, packetsPerFrame)); // 10 s
            BufferWindow w = b.window();
            assertEquals(10_000, w.liveTimeMs, 100, "vremenska osa iz PCR-a");
            assertTrue(w.availableMs() >= 1_900 && w.availableMs() <= 3_100,
                    "TR-011: raspoloživo ~3 s nezavisno od bitrate-a, dobijeno " + w.availableMs() + " ms");
            assertTrue(w.oldestPlayable >= w.oldestOffset, "FR-023.08");
            assertTrue(w.newestPlayable > w.oldestPlayable, "FR-023.09");
        }
    }

    @Test
    void readerWaitsForNewDataAndExpiresWhenOverwritten() throws Exception {
        TimeshiftBuffer b = buffer(2_000);
        b.reset(1, 1, Quality.LOW);
        SynthTs s = new SynthTs();
        write(b, 1, s.stream(0, 25, 5));
        TimeshiftBuffer.Reader r = b.openReader(b.oldestPlayable());
        assertNotNull(r);
        readAll(b, r);
        assertEquals(TimeshiftBuffer.READ_WAIT, b.read(r, new byte[188], 0, 188, 50), "WAIT nije kraj toka");
        write(b, 1, s.stream(25, 10, 5));
        assertTrue(b.read(r, new byte[188], 0, 188, 0) > 0, "FR-023.06: čitanje dok traje upis");
        // pauza: čitač stoji, upis se nastavlja dok pozicija ne bude prepisana (FR-023.02, FR-026.01)
        write(b, 1, s.stream(35, 150, 5));
        assertEquals(TimeshiftBuffer.READ_EXPIRED, b.read(r, new byte[188], 0, 188, 0));
        assertFalse(b.isAvailable(r.position()));
        assertNotNull(b.openReader(b.oldestPlayable()), "FR-026.02: nastavak od najstarije reproduktivne pozicije");
    }

    @Test
    void readerPrefixStartsWithPatPmtThenKeyframe() throws Exception {
        TimeshiftBuffer b = buffer(60_000);
        b.reset(1, 1, Quality.MEDIUM);
        write(b, 1, new SynthTs().stream(0, 60, 4));
        long pos = b.playableAtOrBefore(b.window().writeOffset);
        byte[] data = readAll(b, b.openReader(pos));
        assertEquals(0, TsPacket.pid(data, 0), "prvi je PAT");
        assertEquals(SynthTs.PMT_PID, TsPacket.pid(data, 188), "drugi je PMT");
        assertTrue(TsPacket.randomAccessIndicator(data, 376), "zatim ključni kadar");
    }

    @Test
    void concurrentWriteAndReadPreserveIntegrity() throws Exception {
        TimeshiftBuffer b = buffer(600_000);
        b.reset(1, 1, Quality.HIGH);
        SynthTs s = new SynthTs();
        byte[] first = s.stream(0, 1, 3);
        write(b, 1, first);
        TimeshiftBuffer.Reader r = b.openReader(b.window().oldestOffset);
        byte[] all = s.stream(1, 2_000, 6);
        Thread writer = new Thread(() -> write(b, 1, all));
        ByteArrayOutputStream got = new ByteArrayOutputStream();
        writer.start();
        byte[] buf = new byte[3_000];
        long expected = 2 * TsPacket.SIZE + first.length + all.length; // + PAT/PMT prefiks
        while (got.size() < expected) {
            int n = b.read(r, buf, 0, buf.length, 2_000);
            assertTrue(n > 0, "čitanje ne sme da stane dok producent piše");
            got.write(buf, 0, n);
        }
        writer.join();
        byte[] g = got.toByteArray();
        assertEquals(0, TsPacket.pid(g, 0), "čitač prvo vraća PAT/PMT segmenta");
        g = java.util.Arrays.copyOfRange(g, 2 * TsPacket.SIZE, g.length);
        byte[] e = new byte[first.length + all.length];
        System.arraycopy(first, 0, e, 0, first.length);
        System.arraycopy(all, 0, e, first.length, all.length);
        assertArrayEquals(e, g, "NFR-005: pročitano = primljeno, isti redosled (FR-023.05)");
    }

    @Test
    void resetDropsPreviousServiceAndStaleRoute() throws Exception {
        TimeshiftBuffer b = buffer(60_000);
        b.reset(1, 1, Quality.LOW);
        write(b, 1, new SynthTs().stream(0, 50, 4));
        TimeshiftBuffer.Reader old = b.openReader(b.oldestPlayable());
        b.reset(2, 2, Quality.LOW);
        assertEquals(TimeshiftBuffer.READ_CLOSED, b.read(old, new byte[188], 0, 188, 0));
        assertEquals(0, b.window().bytes, "FR-030.01: sadržaj prethodnog servisa obrisan");
        write(b, 1, new SynthTs().stream(50, 10, 4)); // zakasneli paketi stare rute
        assertEquals(0, b.window().bytes, "FR-030.04: zakasneli podaci se odbacuju");
        assertTrue(b.staleBytesDropped() > 0);
    }

    @Test
    void qualitySpliceHasNoGapOrRepeatAndKeepsOldContent() throws Exception {
        TimeshiftBuffer b = buffer(60_000);
        AtomicReference<Long> boundary = new AtomicReference<>();
        b.setListener((route, q, off) -> boundary.set(off));
        b.reset(1, 1, Quality.LOW);
        SynthTs low = new SynthTs(), high = new SynthTs();
        write(b, 1, low.stream(0, 60, 3));                 // LOW kadrovi 0–59
        b.beginCandidate(2, Quality.HIGH);
        write(b, 2, high.stream(55, 30, 12));             // HIGH stiže od kadra 55 (ključni na 75)
        assertTrue(b.candidateReady(), "FR-031.04: kandidat ima ključni kadar posle poslednjeg upisanog");
        assertTrue(b.requestCommit());
        write(b, 1, low.stream(60, 30, 3));                // stara ruta nastavlja do kadra K=75
        write(b, 2, high.stream(85, 20, 12));
        assertNotNull(boundary.get(), "granica G upisana");
        List<Segment> segs = b.segments();
        assertEquals(2, segs.size());
        assertEquals(Quality.LOW, segs.get(0).quality, "FR-032.03: stari sadržaj ostaje LOW");
        assertEquals(Quality.HIGH, segs.get(1).quality);
        assertEquals(Quality.HIGH, b.segmentAt(b.window().writeOffset - 188).quality, "FR-034.01");
        List<Long> pts = videoPts(readAll(b, b.openReader(b.window().oldestOffset)));
        assertEquals(105, pts.size(), "kadrovi 0–104 tačno jednom");
        for (int i = 1; i < pts.size(); i++) {
            assertEquals(3600, pts.get(i) - pts.get(i - 1), "FR-032.05: bez preskoka i ponavljanja na granici");
        }
    }

    @Test
    void abortedCandidateLeavesBufferUntouched() throws Exception {
        TimeshiftBuffer b = buffer(60_000);
        b.reset(1, 1, Quality.MEDIUM);
        SynthTs s = new SynthTs();
        write(b, 1, s.stream(0, 40, 3));
        long before = b.window().writeOffset;
        b.beginCandidate(2, Quality.HIGH);
        write(b, 2, new SynthTs().stream(30, 30, 12));
        b.abortCandidate();
        write(b, 2, new SynthTs().stream(60, 5, 12)); // kasni paketi odbačenog kandidata
        assertEquals(before, b.window().writeOffset, "FR-037.03: bafer nepromenjen");
        assertEquals(1, b.segments().size());
        write(b, 1, s.stream(40, 5, 3));
        assertTrue(b.window().writeOffset > before, "FR-037.02: prethodna isporuka se nastavlja");
    }

    @Test
    void lagIsMeasuredInMediaTime() {
        TimeshiftBuffer b = buffer(60_000);
        b.reset(1, 1, Quality.LOW);
        write(b, 1, new SynthTs().stream(0, 250, 3)); // 10 s
        long pos = b.playableAtOrBefore(b.window().writeOffset);
        assertTrue(b.lagMs(pos) <= 1_000, "najnovija reproduktivna pozicija je blizu LIVE");
        long old = b.oldestPlayable();
        assertEquals(10_000, b.lagMs(old), 100, "FR-029.01: zaostatak = LIVE − pozicija");
    }
}
