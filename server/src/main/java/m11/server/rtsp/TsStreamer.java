package m11.server.rtsp;

import m11.server.common.Log;
import m11.server.media.Ts;
import m11.server.media.TsFileIndex;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.function.BooleanSupplier;

/**
 * Šalje jedan TS fajl kao kontinuirani LIVE tok u RTP paketima (RFC 2250, PT 33, 7 TS paketa po RTP paketu).
 *
 * <ul>
 *   <li>Počinje od ključnog kadra na aktuelnoj poziciji zajedničkog sata (FR-001.02), uz ubačene PAT i PMT.</li>
 *   <li>Tempira slanje po PCR-u u odnosu na zajednički sat, pa su LOW/MEDIUM/HIGH vremenski usklađeni (FR-002.04).</li>
 *   <li>Na kraju fajla nastavlja od početka i pomera PCR/PTS/DTS za trajanje petlje, pa tok izgleda neprekidno.</li>
 *   <li>Prepisuje continuity_counter po PID-u, da bi tok ostao konzistentan i posle ubacivanja tabela i petlje.</li>
 * </ul>
 */
final class TsStreamer implements Runnable {
    private static final String TAG = "TsStreamer";
    private static final int TS_PER_RTP = 7;
    private static final int RTP_HEADER = 12;
    private static final long MAX_LEAD_MS = 0; // ne slati ispred LIVE ivice

    private final TsFileIndex index;
    private final LiveClock clock;
    private final RtpSink sink;
    private final BooleanSupplier outage;
    private final String label;
    private final int ssrc;
    private volatile boolean running = true;
    private Thread thread;

    private final int[] cc = new int[8192];
    private final byte[] rtp = new byte[RTP_HEADER + TS_PER_RTP * Ts.PACKET];
    private int rtpFill = 0;
    private int seq;
    private long rtpTimestamp90k;
    private long packetsSent;

    volatile int firstSeq;
    final long firstRtpTime;

    TsStreamer(TsFileIndex index, LiveClock clock, RtpSink sink, BooleanSupplier outage, String label) {
        this.index = index;
        this.clock = clock;
        this.sink = sink;
        this.outage = outage;
        this.label = label;
        java.util.Random r = new java.util.Random();
        this.ssrc = r.nextInt();
        this.seq = r.nextInt(0x10000);
        this.firstSeq = seq;
        java.util.Arrays.fill(cc, -1);
        // Početna tačka se određuje odmah (pri PLAY), da bi RTP-Info nosio tačan seq/rtptime.
        long now = System.currentTimeMillis();
        this.startLoop = clock.loopIndex(now);
        this.startPositionMs = clock.positionMs(now);
        this.startKey = index.keyframeAtOrBefore(startPositionMs);
        this.startPacket = index.keyframePacket(startKey);
        this.firstRtpTime = (index.pcrAtOrBefore(startPacket) + startLoop * clock.durationMs * 90) & 0xFFFFFFFFL;
    }

    private final long startLoop;
    private final long startPositionMs;
    private final int startKey;
    private final long startPacket;

    int ssrc() {
        return ssrc;
    }

    void start() {
        thread = new Thread(this, "rtp-" + label);
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    long packetsSent() {
        return packetsSent;
    }

    @Override
    public void run() {
        long loop = startLoop;
        long packet = startPacket;
        long loopDelta90k = loop * clock.durationMs * 90;
        rtpTimestamp90k = firstRtpTime;
        Log.i(TAG, label + ": start od pozicije " + startPositionMs + " ms (ključni kadar " + startKey + ", paket "
                + packet + ", petlja " + loop + ") → " + sink.describe());
        byte[] buf = new byte[Ts.PACKET * 512];
        try (FileChannel ch = FileChannel.open(index.file, StandardOpenOption.READ)) {
            // Ubaci PAT i PMT pre prvog ključnog kadra da bi prijemnik odmah mogao da parsira tok.
            emit(index.patPacket.clone(), 0, 0);
            emit(index.pmtPacket.clone(), 0, 0);
            ch.position(packet * Ts.PACKET);
            while (running) {
                ByteBuffer bb = ByteBuffer.wrap(buf);
                int n = 0;
                while (bb.hasRemaining()) {
                    int r = ch.read(bb);
                    if (r < 0) break;
                    n += r;
                }
                int whole = (n / Ts.PACKET) * Ts.PACKET;
                for (int o = 0; o < whole && running; o += Ts.PACKET) {
                    if (Ts.pid(buf, o) == index.pcrPid && Ts.hasPcr(buf, o)) {
                        long pcr = Ts.pcrBase(buf, o);
                        long mediaMs = (pcr - index.firstPcr()) / 90;
                        long target = clock.wallTimeOf(loop, mediaMs) + MAX_LEAD_MS;
                        flush();
                        long wait = target - System.currentTimeMillis();
                        if (wait > 0) Thread.sleep(wait);
                        rtpTimestamp90k = (pcr + loopDelta90k) & 0xFFFFFFFFL;
                    }
                    emit(buf, o, loopDelta90k);
                }
                if (whole < buf.length) {
                    // Kraj fajla: nova petlja, vremenske oznake se pomeraju za trajanje fajla.
                    flush();
                    loop++;
                    loopDelta90k = loop * clock.durationMs * 90;
                    audioAfterWrap = true;
                    ch.position(0);
                    Log.i(TAG, label + ": nova petlja " + loop);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (running) Log.w(TAG, label + ": prekid slanja – " + e.getMessage());
        } finally {
            running = false;
            Log.i(TAG, label + ": zaustavljen, poslato TS paketa: " + packetsSent);
        }
    }

    /**
     * Prelaz petlje: AAC okviri se ne poklapaju tačno sa trajanjem fajla, pa se audio PES-ovi nove petlje koji bi
     * se vremenski preklopili sa već poslatim zvukom odbacuju – ali SAMO neposredno posle prelaza petlje.
     * (Ranija verzija je proveru radila stalno i odbacivala svaki PES kraći od prethodnog: ~15 % zvuka nedostajalo.)
     */
    private long lastAudioPts = -1;
    private long lastAudioPesDuration = 0;
    private boolean audioAfterWrap = false;
    private boolean droppingAudioPes = false;

    private void emit(byte[] b, int o, long delta) throws IOException {
        int pid = Ts.pid(b, o);
        if (delta != 0) Ts.shiftTimestamps(b, o, delta);
        if (pid == index.audioPid) {
            if (Ts.pusi(b, o)) {
                int at = Ts.pesPtsIndex(b, o);
                long pts = at >= 0 ? Ts.readTimestamp(b, at) : -1;
                droppingAudioPes = audioAfterWrap && pts >= 0 && lastAudioPts >= 0
                        && pts < lastAudioPts + lastAudioPesDuration;
                if (!droppingAudioPes && pts >= 0) {
                    if (!audioAfterWrap && lastAudioPts >= 0 && pts - lastAudioPts > 0 && pts - lastAudioPts < 90_000) {
                        lastAudioPesDuration = pts - lastAudioPts;
                    }
                    lastAudioPts = pts;
                    audioAfterWrap = false;
                }
            }
            if (droppingAudioPes) return;
        }
        if (Ts.hasPayload(b, o)) {
            cc[pid] = (cc[pid] + 1) & 0x0F;
            Ts.setCc(b, o, cc[pid]);
        } else if (cc[pid] >= 0) {
            Ts.setCc(b, o, cc[pid]);
        }
        System.arraycopy(b, o, rtp, RTP_HEADER + rtpFill * Ts.PACKET, Ts.PACKET);
        rtpFill++;
        if (rtpFill == TS_PER_RTP) flush();
    }

    private void flush() throws IOException {
        if (rtpFill == 0) return;
        rtp[0] = (byte) 0x80;
        rtp[1] = 33; // MP2T
        rtp[2] = (byte) (seq >> 8);
        rtp[3] = (byte) seq;
        long ts = rtpTimestamp90k;
        rtp[4] = (byte) (ts >> 24);
        rtp[5] = (byte) (ts >> 16);
        rtp[6] = (byte) (ts >> 8);
        rtp[7] = (byte) ts;
        rtp[8] = (byte) (ssrc >> 24);
        rtp[9] = (byte) (ssrc >> 16);
        rtp[10] = (byte) (ssrc >> 8);
        rtp[11] = (byte) ssrc;
        int len = RTP_HEADER + rtpFill * Ts.PACKET;
        packetsSent += rtpFill;
        rtpFill = 0;
        seq = (seq + 1) & 0xFFFF;
        if (!outage.getAsBoolean()) sink.send(rtp, len);
    }
}
