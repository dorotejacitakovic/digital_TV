package m11.core.rtp;

import m11.core.platform.Clock;
import m11.core.platform.Diag;
import m11.core.ts.TsPacket;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * MW-07 RTP Receiver: prima RTP pakete jedne rute, proverava zaglavlje (RFC 3550) i payload type 33 (MP2T,
 * RFC 2250), prati redosled po sequence broju, izdvaja MPEG-TS (FR-007.03/04) i grana ga ka baferu i PSI
 * parseru (TR-005, D25). Prekid prijema (nema paketa duže od roka) prijavljuje kao receiveLost, a ponovni
 * dolazak paketa kao receiveRestored (FR-044, odgovori tačka 18: rok 3 s).
 * onRtpPacket se poziva iz jedne niti transporta (RTSP interleaved ili UDP).
 */
public final class RtpReceiver {
    public interface Listener {
        void onReceiveLost(long routeId);

        void onReceiveRestored(long routeId);
    }

    private static final String TAG = "RTP";
    public static final long DEFAULT_LOSS_TIMEOUT_MS = 3_000;

    private final long routeId;
    private final Clock clock;
    private final Diag diag;
    private final List<TsSink> sinks = new CopyOnWriteArrayList<>();
    private volatile Listener listener;
    private final long lossTimeoutMs;

    private int expectedSeq = -1;
    private long ssrc = -1;
    private volatile long lastPacketMs;
    private volatile boolean lost = false;
    private volatile boolean started = false;

    private volatile long rtpPackets, tsPackets, bytes, lostPackets, duplicateOrLate, malformed;
    private long rateWindowStartMs, rateWindowBytes;
    private volatile long bitrateBps;

    public RtpReceiver(long routeId, Clock clock, Diag diag, long lossTimeoutMs) {
        this.routeId = routeId;
        this.clock = clock;
        this.diag = diag;
        this.lossTimeoutMs = lossTimeoutMs;
        this.lastPacketMs = clock.monotonicMs();
        this.rateWindowStartMs = lastPacketMs;
    }

    public long routeId() {
        return routeId;
    }

    public void addSink(TsSink sink) {
        sinks.add(sink);
    }

    public boolean hasSink(TsSink sink) {
        return sinks.contains(sink);
    }

    public void removeSink(TsSink sink) {
        sinks.remove(sink);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** Početak nadzora (posle PLAY); rok za prvi paket teče od ovog trenutka. */
    public void start() {
        lastPacketMs = clock.monotonicMs();
        started = true;
    }

    public void stop() {
        started = false;
    }

    public boolean isLost() {
        return lost;
    }

    public void onRtpPacket(byte[] b, int off, int len) {
        if (len < 12 || ((b[off] >> 6) & 0x3) != 2) {
            malformed++;
            return;
        }
        boolean padding = (b[off] & 0x20) != 0;
        boolean extension = (b[off] & 0x10) != 0;
        int csrc = b[off] & 0x0F;
        int pt = b[off + 1] & 0x7F;
        int seq = ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
        long pktSsrc = ((long) (b[off + 8] & 0xFF) << 24) | ((b[off + 9] & 0xFF) << 16) | ((b[off + 10] & 0xFF) << 8)
                | (b[off + 11] & 0xFF);
        int header = 12 + 4 * csrc;
        if (extension) {
            if (len < header + 4) { malformed++; return; }
            header += 4 + 4 * (((b[off + header + 2] & 0xFF) << 8) | (b[off + header + 3] & 0xFF));
        }
        int payloadLen = len - header;
        if (padding && payloadLen > 0) payloadLen -= b[off + len - 1] & 0xFF;
        if (pt != 33 || payloadLen < TsPacket.SIZE) {
            malformed++;
            return;
        }
        if (pktSsrc != ssrc) { // novi izvor (npr. nova RTSP sesija): redosled kreće iznova
            ssrc = pktSsrc;
            expectedSeq = -1;
        }
        if (expectedSeq >= 0) {
            int diff = (seq - expectedSeq) & 0xFFFF;
            if (diff >= 0x8000) { // stariji od očekivanog: duplikat ili zakasneli paket
                duplicateOrLate++;
                return;
            }
            if (diff > 0) {
                lostPackets += diff;
                diag.w(TAG, "ruta " + routeId + ": izgubljeno " + diff + " RTP paketa (seq " + expectedSeq + "→" + seq + ")");
            }
        }
        expectedSeq = (seq + 1) & 0xFFFF;
        long now = clock.monotonicMs();
        lastPacketMs = now;
        rtpPackets++;
        int whole = (payloadLen / TsPacket.SIZE) * TsPacket.SIZE;
        if (whole != payloadLen) malformed++;
        int p = off + header;
        if (!TsPacket.sync(b, p)) { // RFC 2250: payload počinje celim TS paketom
            malformed++;
            return;
        }
        tsPackets += whole / TsPacket.SIZE;
        bytes += whole;
        rateWindowBytes += whole;
        if (now - rateWindowStartMs >= 1000) {
            bitrateBps = rateWindowBytes * 8_000 / (now - rateWindowStartMs);
            rateWindowStartMs = now;
            rateWindowBytes = 0;
        }
        for (TsSink s : sinks) s.onTs(routeId, b, p, whole);
        if (lost) {
            lost = false;
            diag.i(TAG, "ruta " + routeId + ": prijem obnovljen");
            Listener l = listener;
            if (l != null) l.onReceiveRestored(routeId);
        }
    }

    /** Vremenski događaj (T): poziva se periodično (npr. svakih 250 ms) iz Scheduler-a. */
    public void checkTimeout() {
        if (!started || lost) return;
        long silent = clock.monotonicMs() - lastPacketMs;
        if (silent >= lossTimeoutMs) {
            lost = true;
            bitrateBps = 0;
            diag.w(TAG, "ruta " + routeId + ": nema RTP paketa " + silent + " ms – prekid prijema");
            Listener l = listener;
            if (l != null) l.onReceiveLost(routeId);
        }
    }

    public RtpStats stats() {
        return new RtpStats(rtpPackets, tsPackets, bytes, lostPackets, duplicateOrLate, malformed, !lost, bitrateBps);
    }
}
