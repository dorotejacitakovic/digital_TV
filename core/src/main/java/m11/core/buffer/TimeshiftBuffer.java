package m11.core.buffer;

import m11.core.model.Quality;
import m11.core.platform.Diag;
import m11.core.rtp.TsSink;
import m11.core.ts.TsPacket;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * MW-08 Timeshift bafer – lokalni bafer aktivnog servisa (HLR-023, HLR-030, HLR-032).
 *
 * <p><b>Producer–consumer (TR-010).</b> RTP prijemnik upisuje kompletan MPEG-TS (pre demultipleksiranja)
 * pozivom {@link #onTs}; Playback Adapter čita preko {@link Reader} nezavisno od upisa. Upis teče i dok je
 * reprodukcija pauzirana (FR-023.01–03). Čitanje vraća DATA, WAIT (nema još novih podataka), EXPIRED (pozicija
 * je prepisana) ili CLOSED (API 9.4).
 *
 * <p><b>Kapacitet u medijskom vremenu (TR-011).</b> Vremenska osa bafera se gradi iz PCR-a dolaznog toka,
 * nezavisno od bitrate-a; najstariji sadržaj se odbacuje kad interval pređe kapacitet (FR-023.07).
 *
 * <p><b>Pozicije.</b> Logički pomeraji u bajtovima monotono rastu kroz ceo život bafera. Reproduktivne pozicije
 * su početci ključnih kadrova (RAI + video PES); evidentiraju se najstarija i najnovija (FR-023.08/09).
 *
 * <p><b>Promena kvaliteta (FR-032, D15, D16).</b> Kandidat drugog kvaliteta se prima u odvojenu pripremnu
 * zonu, dok stara ruta i dalje upisuje (make-before-break). Pri potvrdi se bira ključni kadar kandidata K čiji
 * je PTS posle poslednjeg upisanog video PTS-a stare rute; stara ruta upisuje do trenutka kada njen video stigne
 * do K, a zatim se nastavlja kandidatom od K. Tako granica G ne preskače i ne ponavlja sadržaj u nominalnim
 * uslovima (FR-032.05), a stari sadržaj ostaje u svom kvalitetu (FR-032.03). Ako kandidat ne uspe, pripremna
 * zona se odbacuje bez uticaja na bafer (FR-037.03).
 */
public final class TimeshiftBuffer implements TsSink {
    public static final int READ_WAIT = 0;
    public static final int READ_CLOSED = -1;
    public static final int READ_EXPIRED = -2;

    public interface Listener {
        /** Granica kvaliteta je upisana; poziva se van zaključavanja bafera. */
        void onQualityBoundary(long routeId, Quality quality, long boundaryOffset);
    }

    private static final String TAG = "BUF";
    private static final int CHUNK = TsPacket.SIZE * 256;
    private static final long PTS_MASK = (1L << 33) - 1;
    private static final long MAX_PCR_STEP_90K = 2 * 90_000;

    private final Diag diag;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition dataAvailable = lock.newCondition();
    private volatile long capacity90k;
    private final long maxBytes;
    private volatile Listener listener;

    private static final class Chunk {
        final long start;
        final byte[] data = new byte[CHUNK];
        int len;
        final long firstTime90k;

        Chunk(long start, long firstTime90k) {
            this.start = start;
            this.firstTime90k = firstTime90k;
        }

        long end() {
            return start + len;
        }
    }

    private final ArrayDeque<Chunk> chunks = new ArrayDeque<>();
    private final PointIndex timeIndex = new PointIndex(); // pomeraj → vreme, na svakom PCR-u
    private final PointIndex keys = new PointIndex();      // reproduktivne pozicije (ključni kadrovi)
    private final List<Segment> segments = new ArrayList<>();
    private final List<Reader> readers = new ArrayList<>();
    private long oldestOffset = 0;
    private long writeOffset = 0;
    private long bytes = 0;
    private long sessionId = -1;
    private boolean released = false;

    // Vremenska osa (90 kHz), monotona; diskontinuiteti PCR-a ne pomeraju osu.
    private long timeline90k = 0;
    private long lastPcr = -1;

    // Aktivna ruta koja upisuje.
    private long activeRoute = -1;
    private Segment activeSegment;
    private int activePmtPid = -1;
    private long lastVideoPts = -1;
    private long staleBytesDropped = 0;
    private long discontinuities = 0;

    // Kandidat drugog kvaliteta (pripremna zona).
    private Candidate cand;

    private static final class Candidate {
        final long routeId;
        final Quality quality;
        byte[] data = new byte[TsPacket.SIZE * 2048];
        int len;
        final PointIndex keys = new PointIndex(); // pomeraj u data, -, pts
        byte[] pat, pmt;
        int pmtPid = -1;
        boolean commitRequested;
        /** PTS ključnog kadra K na kojem se pravi granica G. */
        long splicePts = -1;
        long spliceDataOffset = -1;
        /** Stara ruta je stigla do K: njeni dalji podaci se odbacuju dok kandidat ne isporuči K. */
        boolean activeFrozen;

        Candidate(long routeId, Quality quality) {
            this.routeId = routeId;
            this.quality = quality;
        }
    }

    private Boundary pendingEvent;

    private static final class Boundary {
        final long routeId;
        final Quality quality;
        final long offset;

        Boundary(long routeId, Quality quality, long offset) {
            this.routeId = routeId;
            this.quality = quality;
            this.offset = offset;
        }
    }

    /**
     * @param capacityMs kapacitet u medijskom vremenu (podrazumevano 60 000, odgovori tačka 13)
     * @param maxBytes   zaštitna granica memorije (npr. 96 MiB), nezavisna od vremenskog kapaciteta
     */
    public TimeshiftBuffer(long capacityMs, long maxBytes, Diag diag) {
        this.capacity90k = capacityMs * 90;
        this.maxBytes = maxBytes;
        this.diag = diag;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setCapacityMs(long ms) {
        capacity90k = ms * 90;
    }

    public long capacityMs() {
        return capacity90k / 90;
    }

    // ------------------------------------------------------------------ upravljanje (Session Manager, MW-05)

    /**
     * Nova sesija servisa (FR-030.01/02): briše sav sadržaj prethodnog servisa, zatvara čitače i postavlja
     * aktivnu rutu. Pomeraji nastavljaju da rastu, pa zastareli čitač nikad ne vidi tuđe podatke.
     */
    public void reset(long newSessionId, long routeId, Quality quality) {
        lock.lock();
        try {
            for (Reader r : readers) r.closed = true;
            readers.clear();
            chunks.clear();
            timeIndex.clear();
            keys.clear();
            segments.clear();
            bytes = 0;
            oldestOffset = writeOffset;
            released = false;
            sessionId = newSessionId;
            activeRoute = routeId;
            activeSegment = new Segment(writeOffset, routeId, quality);
            segments.add(activeSegment);
            activePmtPid = -1;
            lastVideoPts = -1;
            lastPcr = -1;
            cand = null;
            dataAvailable.signalAll();
            diag.i(TAG, "reset za sesiju " + newSessionId + " (ruta " + routeId + ", " + quality + ")");
        } finally {
            lock.unlock();
        }
    }

    /** Početak pripreme drugog kvaliteta istog servisa (SC-02 M05). */
    public void beginCandidate(long routeId, Quality quality) {
        lock.lock();
        try {
            cand = new Candidate(routeId, quality);
            diag.i(TAG, "kandidat " + quality + " (ruta " + routeId + ") – priprema, postojeći sadržaj se čuva");
        } finally {
            lock.unlock();
        }
    }

    /** Kandidat je spreman kada isporučuje validan tok: PAT, PMT i bar jedan ključni kadar (FR-031.04). */
    public boolean candidateReady() {
        lock.lock();
        try {
            return cand != null && cand.pat != null && cand.pmt != null && cand.keys.size() > 0;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Potvrda prelaza (SC-02 M06). Bira se ključni kadar K prvi posle poslednjeg upisanog video kadra stare rute
     * (po GOP-u aktivnog toka; tokovi su vremenski usklađeni, FR-002.04). Stara ruta upisuje dok njen video ne
     * stigne do K, a kandidat se nastavlja od svog ključnog kadra K – kojim god redom ta dva događaja stignu.
     * Ako stara ruta više ne upisuje (prekid), pozvati {@link #commitCandidateNow()}.
     *
     * @return false ako kandidat još nije spreman
     */
    public boolean requestCommit() {
        Boundary ev;
        lock.lock();
        try {
            if (cand == null || cand.pat == null || cand.pmt == null || cand.keys.size() == 0) return false;
            cand.commitRequested = true;
            cand.splicePts = chooseSplicePts(cand);
            diag.i(TAG, "prelaz na " + cand.quality + " zakazan na ključnom kadru PTS " + cand.splicePts
                    + " (poslednji upisani " + lastVideoPts + ")");
            trySplice();
            ev = takeEvent();
        } finally {
            lock.unlock();
        }
        fire(ev);
        return true;
    }

    /** Prelaz bez čekanja stare rute (stara ruta ne upisuje), od prvog pogodnog ključnog kadra kandidata. */
    public boolean commitCandidateNow() {
        Boundary ev;
        lock.lock();
        try {
            if (cand == null || cand.pat == null || cand.pmt == null || cand.keys.size() == 0) return false;
            cand.commitRequested = true;
            cand.activeFrozen = true;
            int k = -1;
            for (int i = 0; i < cand.keys.size() && k < 0; i++) {
                if (lastVideoPts < 0 || ptsAfter(cand.keys.pts(i), lastVideoPts)) k = i;
            }
            if (k < 0) k = cand.keys.size() - 1; // nema novijeg: kratko ponavljanje je bolje od prekida
            cand.splicePts = cand.keys.pts(k);
            trySplice();
            ev = takeEvent();
        } finally {
            lock.unlock();
        }
        fire(ev);
        return true;
    }

    private long chooseSplicePts(Candidate c) {
        for (int i = 0; i < c.keys.size(); i++) { // kandidat već ima noviji ključni kadar
            if (lastVideoPts < 0 || ptsAfter(c.keys.pts(i), lastVideoPts)) return c.keys.pts(i);
        }
        long gop = 90_000;
        if (keys.size() >= 2) {
            long d = (keys.pts(keys.size() - 1) - keys.pts(keys.size() - 2)) & PTS_MASK;
            if (d > 0 && d <= 10 * 90_000) gop = d;
        }
        long k = c.keys.pts(c.keys.size() - 1);
        if (lastVideoPts >= 0) {
            while (!ptsAfter(k, lastVideoPts)) k = (k + gop) & PTS_MASK;
        }
        return k;
    }

    /** Pravi granicu kada je stara ruta stigla do K i kandidat ima ključni kadar na K (ili prvi posle K). */
    private void trySplice() {
        Candidate c = cand;
        if (c == null || !c.commitRequested || !c.activeFrozen) return;
        for (int i = 0; i < c.keys.size(); i++) {
            if (!ptsAfter(c.splicePts, c.keys.pts(i))) { // pts >= K
                c.spliceDataOffset = c.keys.offset(i);
                if (c.keys.pts(i) != c.splicePts) {
                    diag.w(TAG, "kandidat nema ključni kadar na " + c.splicePts + ", prelaz na " + c.keys.pts(i));
                }
                splice();
                return;
            }
        }
    }

    /**
     * Nastavak iste sesije novom rutom posle prekida prijema (SC-02 M10): sadržaj se ne briše, a nova ruta počinje
     * novi segment. Deo programa koji nedostaje između tokova označava se granicom kao kod promene kvaliteta (t. 18).
     */
    public void continueWithRoute(long routeId, Quality quality) {
        lock.lock();
        try {
            cand = null;
            activeRoute = routeId;
            activeSegment = new Segment(writeOffset, routeId, quality);
            segments.add(activeSegment);
            activePmtPid = -1;
            lastPcr = -1;
            diag.i(TAG, "nastavak sesije rutom " + routeId + " (" + quality + ") od " + writeOffset);
        } finally {
            lock.unlock();
        }
    }

    public long activeRoute() {
        lock.lock();
        try {
            return activeRoute;
        } finally {
            lock.unlock();
        }
    }

    /** Odbacuje kandidata (neuspeh ili otkazivanje promene kvaliteta, FR-037.03); bafer ostaje netaknut. */
    public void abortCandidate() {
        lock.lock();
        try {
            if (cand != null) diag.i(TAG, "kandidat " + cand.quality + " odbačen");
            cand = null;
        } finally {
            lock.unlock();
        }
    }

    public boolean hasCandidate() {
        lock.lock();
        try {
            return cand != null;
        } finally {
            lock.unlock();
        }
    }

    /** Oslobađa bafer na kraju sesije (API 9.4 release). */
    public void release() {
        lock.lock();
        try {
            released = true;
            for (Reader r : readers) r.closed = true;
            readers.clear();
            chunks.clear();
            timeIndex.clear();
            keys.clear();
            segments.clear();
            cand = null;
            bytes = 0;
            dataAvailable.signalAll();
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------ upis (producent: RTP Receiver, MW-07)

    @Override
    public void onTs(long routeId, byte[] b, int off, int len) {
        Boundary ev;
        lock.lock();
        try {
            if (released) return;
            if (cand != null && routeId == cand.routeId && routeId != activeRoute) {
                appendCandidate(b, off, len);
                trySplice();
            } else if (routeId != activeRoute) {
                staleBytesDropped += len; // FR-030.04: zakasneli podaci prethodne sesije/rute
                return;
            } else if (cand != null && cand.activeFrozen) {
                staleBytesDropped += len; // stara ruta je stigla do K; čeka se K kandidata
            } else {
                for (int o = off; o + TsPacket.SIZE <= off + len; o += TsPacket.SIZE) {
                    if (!TsPacket.sync(b, o)) continue;
                    if (cand != null && cand.commitRequested) {
                        long pts = TsPacket.videoPesPts(b, o);
                        if (pts >= 0 && !ptsAfter(cand.splicePts, pts)) { // stara ruta je stigla do K
                            cand.activeFrozen = true;
                            trySplice();
                            break; // ostatak stare rute se odbacuje
                        }
                    }
                    writePacket(b, o);
                }
            }
            evict();
            dataAvailable.signalAll();
            ev = takeEvent();
        } finally {
            lock.unlock();
        }
        fire(ev);
    }

    private void writePacket(byte[] b, int o) {
        int pid = TsPacket.pid(b, o);
        if (TsPacket.payloadUnitStart(b, o)) {
            if (pid == TsPacket.PID_PAT) {
                activeSegment.pat = Arrays.copyOfRange(b, o, o + TsPacket.SIZE);
                activePmtPid = firstPmtPid(b, o);
            } else if (pid == activePmtPid) {
                activeSegment.pmt = Arrays.copyOfRange(b, o, o + TsPacket.SIZE);
            }
        }
        if (TsPacket.hasPcr(b, o)) {
            long pcr = TsPacket.pcrBase(b, o);
            if (lastPcr >= 0) {
                long d = (pcr - lastPcr) & PTS_MASK;
                if (d <= MAX_PCR_STEP_90K) {
                    timeline90k += d;
                } else {
                    discontinuities++;
                    diag.w(TAG, "PCR diskontinuitet (" + (d > PTS_MASK / 2 ? "unazad" : "skok") + "), vremenska osa nastavlja");
                }
            }
            lastPcr = pcr;
            timeIndex.add(writeOffset, timeline90k, -1);
        }
        long pts = TsPacket.videoPesPts(b, o);
        if (pts >= 0) {
            lastVideoPts = pts;
            if (TsPacket.randomAccessIndicator(b, o)) keys.add(writeOffset, timeline90k, pts);
        }
        Chunk c = chunks.peekLast();
        if (c == null || c.len == CHUNK) {
            c = new Chunk(writeOffset, timeline90k);
            chunks.addLast(c);
        }
        System.arraycopy(b, o, c.data, c.len, TsPacket.SIZE);
        c.len += TsPacket.SIZE;
        writeOffset += TsPacket.SIZE;
        bytes += TsPacket.SIZE;
    }

    private void appendCandidate(byte[] b, int off, int len) {
        Candidate c = cand;
        for (int o = off; o + TsPacket.SIZE <= off + len; o += TsPacket.SIZE) {
            if (!TsPacket.sync(b, o)) continue;
            int pid = TsPacket.pid(b, o);
            if (TsPacket.payloadUnitStart(b, o)) {
                if (pid == TsPacket.PID_PAT) {
                    c.pat = Arrays.copyOfRange(b, o, o + TsPacket.SIZE);
                    c.pmtPid = firstPmtPid(b, o);
                } else if (pid == c.pmtPid) {
                    c.pmt = Arrays.copyOfRange(b, o, o + TsPacket.SIZE);
                }
            }
            long pts = TsPacket.videoPesPts(b, o);
            if (pts >= 0 && TsPacket.randomAccessIndicator(b, o)) c.keys.add(c.len, 0, pts);
            if (c.len + TsPacket.SIZE > c.data.length) {
                if (c.data.length >= (32 << 20)) trimCandidate(c);
                else c.data = Arrays.copyOf(c.data, c.data.length * 2);
            }
            System.arraycopy(b, o, c.data, c.len, TsPacket.SIZE);
            c.len += TsPacket.SIZE;
        }
    }

    /** Pripremna zona je prevelika (potvrda kasni): zadržava se samo sadržaj od poslednjeg ključnog kadra. */
    private void trimCandidate(Candidate c) {
        if (c.keys.size() == 0) {
            c.len = 0;
            return;
        }
        int from = (int) c.keys.offset(c.keys.size() - 1);
        long keepPts = c.keys.pts(c.keys.size() - 1);
        System.arraycopy(c.data, from, c.data, 0, c.len - from);
        c.len -= from;
        c.keys.clear();
        c.keys.add(0, 0, keepPts);

    }

    /** Upisuje granicu G: PAT/PMT kandidata, pa njegov sadržaj od izabranog ključnog kadra. */
    private void splice() {
        Candidate c = cand;
        if (c == null || c.spliceDataOffset < 0) return;
        long boundary = writeOffset;
        activeRoute = c.routeId;
        activeSegment = new Segment(boundary, c.routeId, c.quality);
        segments.add(activeSegment);
        activePmtPid = -1;
        writePacket(c.pat, 0);
        writePacket(c.pmt, 0);
        for (int o = (int) c.spliceDataOffset; o + TsPacket.SIZE <= c.len; o += TsPacket.SIZE) writePacket(c.data, o);
        cand = null;
        pendingEvent = new Boundary(c.routeId, c.quality, boundary);
        diag.i(TAG, "granica kvaliteta G na " + boundary + ": " + c.quality + " od PTS " + c.splicePts);
    }

    private Boundary takeEvent() {
        Boundary e = pendingEvent;
        pendingEvent = null;
        return e;
    }

    private void fire(Boundary ev) {
        Listener l = listener;
        if (ev != null && l != null) l.onQualityBoundary(ev.routeId, ev.quality, ev.offset);
    }

    /**
     * FR-023.07: odbacuje najstariji sadržaj kada interval pređe kapacitet. Granica se određuje precizno po
     * vremenskoj osi (prvi PCR na ili posle LIVE − kapacitet), nezavisno od veličine blokova; memorija se
     * oslobađa po celim blokovima. Zaštitna granica memorije (maxBytes) odbacuje cele blokove.
     */
    private void evict() {
        long newOldest = oldestOffset;
        long cutoff = timeline90k - capacity90k;
        if (cutoff > 0 && timeIndex.size() > 0) {
            int i = timeIndex.floorTime(cutoff);
            if (i >= 0 && timeIndex.time(i) < cutoff) i++;
            if (i >= 0 && i < timeIndex.size()) newOldest = Math.max(newOldest, timeIndex.offset(i));
        }
        while (bytes > maxBytes && chunks.size() > 1) {
            Chunk first = chunks.removeFirst();
            bytes -= first.len;
            newOldest = Math.max(newOldest, chunks.peekFirst().start);
        }
        while (chunks.size() > 1 && chunks.peekFirst().end() <= newOldest) {
            bytes -= chunks.removeFirst().len;
        }
        if (newOldest != oldestOffset) {
            oldestOffset = newOldest;
            timeIndex.removeBefore(oldestOffset);
            keys.removeBefore(oldestOffset);
            while (segments.size() > 1 && segments.get(1).startOffset <= oldestOffset) segments.remove(0);
        }
    }

    private static int firstPmtPid(byte[] b, int o) {
        int po = TsPacket.payloadOffset(b, o);
        if (po < 0) return -1;
        int p = o + po;
        p += 1 + (b[p] & 0xFF);
        if (p + 12 > o + TsPacket.SIZE) return -1;
        int sectionLength = ((b[p + 1] & 0x0F) << 8) | (b[p + 2] & 0xFF);
        int end = Math.min(p + 3 + sectionLength - 4, o + TsPacket.SIZE);
        for (int q = p + 8; q + 4 <= end; q += 4) {
            int pn = ((b[q] & 0xFF) << 8) | (b[q + 1] & 0xFF);
            if (pn != 0) return ((b[q + 2] & 0x1F) << 8) | (b[q + 3] & 0xFF);
        }
        return -1;
    }

    /** a je posle b (33-bitni PTS sa prelazom preko nule). */
    static boolean ptsAfter(long a, long b) {
        long d = (a - b) & PTS_MASK;
        return d != 0 && d < (1L << 32);
    }

    // ------------------------------------------------------------------ upiti (Playback Controller, MW-09)

    public BufferWindow window() {
        lock.lock();
        try {
            long oldestPlayable = keys.size() > 0 ? keys.offset(0) : -1;
            long newestPlayable = keys.size() > 0 ? keys.offset(keys.size() - 1) : -1;
            long oldestT = keys.size() > 0 ? keys.time(0) / 90 : timeline90k / 90;
            return new BufferWindow(sessionId, oldestOffset, writeOffset, oldestPlayable, newestPlayable,
                    timeline90k / 90, oldestT, bytes, segments.size(),
                    activeSegment != null ? activeSegment.quality : null);
        } finally {
            lock.unlock();
        }
    }

    /** Medijsko vreme (ms) na poziciji, po poslednjem PCR-u pre nje. */
    public long mediaTimeMs(long offset) {
        lock.lock();
        try {
            int i = timeIndex.floor(offset);
            return i >= 0 ? timeIndex.time(i) / 90 : (keys.size() > 0 ? keys.time(0) / 90 : 0);
        } finally {
            lock.unlock();
        }
    }

    /** Zaostatak pozicije za LIVE ivicom u ms (FR-029.01). */
    public long lagMs(long offset) {
        lock.lock();
        try {
            int i = timeIndex.floor(offset);
            long t = i >= 0 ? timeIndex.time(i) : 0;
            return Math.max(0, (timeline90k - t) / 90);
        } finally {
            lock.unlock();
        }
    }

    /** Da li je pozicija još u baferu (FR-026.01). */
    public boolean isAvailable(long offset) {
        lock.lock();
        try {
            return offset >= oldestOffset && offset <= writeOffset;
        } finally {
            lock.unlock();
        }
    }

    /** Najnovija reproduktivna pozicija (Go LIVE, FR-027.02), ili -1. */
    public long newestPlayable() {
        lock.lock();
        try {
            return keys.size() > 0 ? keys.offset(keys.size() - 1) : -1;
        } finally {
            lock.unlock();
        }
    }

    /** Najstarija reproduktivna pozicija (nastavak posle prepisane pauze, FR-026.02), ili -1. */
    public long oldestPlayable() {
        lock.lock();
        try {
            return keys.size() > 0 ? keys.offset(0) : -1;
        } finally {
            lock.unlock();
        }
    }

    /** Poslednja reproduktivna pozicija na ili pre zadate pozicije (npr. pozicije pauze), ili -1. */
    public long playableAtOrBefore(long offset) {
        lock.lock();
        try {
            int i = keys.floor(offset);
            return i >= 0 ? keys.offset(i) : -1;
        } finally {
            lock.unlock();
        }
    }

    /** Reproduktivna pozicija ključnog kadra sa najvećim PTS-om ≤ pts (mapiranje pozicije playera), ili -1. */
    public long playableForPts(long pts) {
        lock.lock();
        try {
            long best = -1;
            for (int k = 0; k < keys.size(); k++) {
                if (!ptsAfter(keys.pts(k), pts)) best = keys.offset(k);
            }
            return best;
        } finally {
            lock.unlock();
        }
    }

    private int keyForPts(long pts) {
        int best = -1;
        for (int k = 0; k < keys.size(); k++) {
            if (!ptsAfter(keys.pts(k), pts)) best = k; else break;
        }
        return best;
    }

    /**
     * Zaostatak za LIVE ivicom za kadar sa datim PTS-om (pozicija prikaza playera), u ms (FR-029.01/03).
     * Vreme kadra = vreme poslednjeg ključnog kadra ≤ pts + razlika PTS-ova. -1 ako pts nije u baferu.
     */
    public long lagMsForPts(long pts) {
        lock.lock();
        try {
            int k = keyForPts(pts);
            if (k < 0) return -1;
            long t = keys.time(k) + ((pts - keys.pts(k)) & PTS_MASK);
            return Math.max(0, (timeline90k - t) / 90);
        } finally {
            lock.unlock();
        }
    }

    /** Segment kadra sa datim PTS-om – kvalitet koji se stvarno prikazuje (FR-034.01/02), ili null. */
    public Segment segmentForPts(long pts) {
        lock.lock();
        try {
            int k = keyForPts(pts);
            return k < 0 ? null : segmentAt(keys.offset(k));
        } finally {
            lock.unlock();
        }
    }

    /** Pozicija ključnog kadra na ili pre kadra sa datim PTS-om (pozicija pauze), ili -1. */
    /** PTS ključnog kadra na reproduktivnoj poziciji (ili poslednjoj pre nje), ili -1. */
    public long keyPtsAt(long offset) {
        lock.lock();
        try {
            int i = keys.floor(offset);
            return i >= 0 ? keys.pts(i) : -1;
        } finally {
            lock.unlock();
        }
    }

    public long playableForPtsOrOldest(long pts) {
        lock.lock();
        try {
            int k = keyForPts(pts);
            return k >= 0 ? keys.offset(k) : -1;
        } finally {
            lock.unlock();
        }
    }

    /** Segment (kvalitet) kojem pripada pozicija (FR-034.01), ili null. */
    public Segment segmentAt(long offset) {
        lock.lock();
        try {
            Segment s = null;
            for (Segment seg : segments) {
                if (seg.startOffset <= offset) s = seg; else break;
            }
            return s;
        } finally {
            lock.unlock();
        }
    }

    public List<Segment> segments() {
        lock.lock();
        try {
            return Collections.unmodifiableList(new ArrayList<>(segments));
        } finally {
            lock.unlock();
        }
    }

    /** Dijagnostički opis stanja (NFR-011): poslednji upisani video PTS i stanje kandidata. */
    public String debugState() {
        lock.lock();
        try {
            StringBuilder sb = new StringBuilder("lastVideoPts=" + lastVideoPts + " keys=" + keys.size());
            if (cand != null) {
                sb.append(" kandidat ").append(cand.quality).append(" bajtova=").append(cand.len)
                        .append(" pat=").append(cand.pat != null).append(" pmt=").append(cand.pmt != null)
                        .append(" ključnih=").append(cand.keys.size());
                for (int k = 0; k < cand.keys.size(); k++) sb.append(' ').append(cand.keys.pts(k));
            }
            return sb.toString();
        } finally {
            lock.unlock();
        }
    }

    public long staleBytesDropped() {
        return staleBytesDropped;
    }

    public long pcrDiscontinuities() {
        return discontinuities;
    }

    // ------------------------------------------------------------------ čitanje (potrošač: Playback Adapter, MW-10)

    /** Čitač sa logičke pozicije; na početku vraća PAT/PMT segmenta da bi player mogao da krene. */
    public final class Reader {
        long pos;
        byte[] prefix;
        int prefixPos;
        boolean closed;
        Chunk cur;

        public long position() {
            lock.lock();
            try {
                return pos;
            } finally {
                lock.unlock();
            }
        }
    }

    /** @return čitač, ili null ako pozicija više nije (ili još nije) u baferu */
    public Reader openReader(long position) {
        lock.lock();
        try {
            if (released || position < oldestOffset || position > writeOffset) return null;
            Reader r = new Reader();
            setPosition(r, position);
            readers.add(r);
            return r;
        } finally {
            lock.unlock();
        }
    }

    /** Interno pomeranje čitača (Resume, Go LIVE); nije korisnički seek. @return false ako pozicija nije dostupna */
    public boolean reposition(Reader r, long position) {
        lock.lock();
        try {
            if (r.closed || position < oldestOffset || position > writeOffset) return false;
            setPosition(r, position);
            dataAvailable.signalAll();
            return true;
        } finally {
            lock.unlock();
        }
    }

    private void setPosition(Reader r, long position) {
        r.pos = position;
        r.cur = null;
        Segment s = segmentAt(position);
        if (s != null && s.pat != null && s.pmt != null) {
            r.prefix = new byte[TsPacket.SIZE * 2];
            System.arraycopy(s.pat, 0, r.prefix, 0, TsPacket.SIZE);
            System.arraycopy(s.pmt, 0, r.prefix, TsPacket.SIZE, TsPacket.SIZE);
        } else {
            r.prefix = null;
        }
        r.prefixPos = 0;
    }

    public void closeReader(Reader r) {
        lock.lock();
        try {
            r.closed = true;
            readers.remove(r);
            dataAvailable.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Čita do len bajtova sa pozicije čitača.
     *
     * @param timeoutMs koliko najduže čekati nove podatke (0 = ne čekati)
     * @return broj bajtova (&gt; 0), {@link #READ_WAIT}, {@link #READ_EXPIRED} ili {@link #READ_CLOSED}
     */
    public int read(Reader r, byte[] dst, int off, int len, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        lock.lockInterruptibly();
        try {
            while (true) {
                if (r.closed || released) return READ_CLOSED;
                if (r.pos < oldestOffset) return READ_EXPIRED;
                if (r.prefix != null && r.prefixPos < r.prefix.length) {
                    int n = Math.min(len, r.prefix.length - r.prefixPos);
                    System.arraycopy(r.prefix, r.prefixPos, dst, off, n);
                    r.prefixPos += n;
                    return n;
                }
                if (r.pos < writeOffset) {
                    Chunk c = r.cur;
                    if (c == null || r.pos < c.start || r.pos >= c.end() || !chunksContain(c)) c = findChunk(r.pos);
                    if (c == null) return READ_EXPIRED;
                    r.cur = c;
                    int from = (int) (r.pos - c.start);
                    int n = Math.min(len, c.len - from);
                    System.arraycopy(c.data, from, dst, off, n);
                    r.pos += n;
                    return n;
                }
                long left = deadline - System.nanoTime();
                if (left <= 0) return READ_WAIT;
                dataAvailable.awaitNanos(left);
            }
        } finally {
            lock.unlock();
        }
    }

    private boolean chunksContain(Chunk c) {
        Chunk first = chunks.peekFirst();
        return first != null && c.start >= first.start;
    }

    private Chunk findChunk(long pos) {
        Iterator<Chunk> it = chunks.descendingIterator(); // čitač je najčešće blizu LIVE ivice
        while (it.hasNext()) {
            Chunk c = it.next();
            if (c.start <= pos) return pos < c.end() ? c : null;
        }
        return null;
    }
}
