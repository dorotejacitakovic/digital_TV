package m11.server.media;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Indeks jednog TS fajla: PID-ovi iz PAT/PMT, položaji PCR-a i ključnih kadrova.
 * Omogućava da server započne isporuku od ključnog kadra na aktuelnoj LIVE poziciji (FR-001.02)
 * i da tempira slanje po PCR-u.
 */
public final class TsFileIndex {
    public final Path file;
    public final long packetCount;
    public int pmtPid = -1;
    public int programNumber = -1;
    public int pcrPid = -1;
    public int videoPid = -1;
    public int audioPid = -1;
    public int videoStreamType = -1;
    public int audioStreamType = -1;
    public byte[] patPacket;
    public byte[] pmtPacket;

    /** Indeksi paketa sa PCR-om i odgovarajuće PCR baze (90 kHz). */
    private long[] pcrIdx = new long[1024];
    private long[] pcrVal = new long[1024];
    private int pcrCount;
    /** Indeksi paketa koji započinju ključni kadar (RAI na video PID-u) i njihov PTS. */
    private long[] keyIdx = new long[256];
    private long[] keyPts = new long[256];
    private int keyCount;
    public long firstVideoPts = -1;

    private TsFileIndex(Path file, long packetCount) {
        this.file = file;
        this.packetCount = packetCount;
    }

    public static TsFileIndex build(Path file) throws IOException {
        long size = Files.size(file);
        if (size % Ts.PACKET != 0) {
            throw new IOException(file + ": veličina nije umnožak 188 bajtova");
        }
        TsFileIndex idx = new TsFileIndex(file, size / Ts.PACKET);
        byte[] buf = new byte[Ts.PACKET * 2048];
        long packet = 0;
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            int fill = 0;
            while ((n = in.read(buf, fill, buf.length - fill)) > 0 || fill > 0) {
                if (n > 0) fill += n;
                int whole = (fill / Ts.PACKET) * Ts.PACKET;
                if (whole == 0 && n <= 0) break;
                for (int o = 0; o < whole; o += Ts.PACKET, packet++) {
                    idx.scanPacket(buf, o, packet);
                }
                System.arraycopy(buf, whole, buf, 0, fill - whole);
                fill -= whole;
                if (n <= 0) break;
            }
        }
        idx.pcrIdx = Arrays.copyOf(idx.pcrIdx, idx.pcrCount);
        idx.pcrVal = Arrays.copyOf(idx.pcrVal, idx.pcrCount);
        idx.keyIdx = Arrays.copyOf(idx.keyIdx, idx.keyCount);
        idx.keyPts = Arrays.copyOf(idx.keyPts, idx.keyCount);
        if (idx.pcrCount == 0 || idx.keyCount == 0 || idx.videoPid < 0) {
            throw new IOException(file + ": nema PCR-a, ključnih kadrova ili video PID-a");
        }
        return idx;
    }

    private void scanPacket(byte[] b, int o, long packet) throws IOException {
        if ((b[o] & 0xFF) != Ts.SYNC) throw new IOException(file + ": izgubljen sync u paketu " + packet);
        int pid = Ts.pid(b, o);
        if (pid == 0 && patPacket == null && Ts.pusi(b, o)) {
            patPacket = Arrays.copyOfRange(b, o, o + Ts.PACKET);
            int p = o + Ts.payloadOffset(b, o);
            p += 1 + (b[p] & 0xFF); // pointer_field
            int sectionLength = ((b[p + 1] & 0x0F) << 8) | (b[p + 2] & 0xFF);
            int end = p + 3 + sectionLength - 4;
            for (int q = p + 8; q + 4 <= end; q += 4) {
                int pn = ((b[q] & 0xFF) << 8) | (b[q + 1] & 0xFF);
                int ppid = ((b[q + 2] & 0x1F) << 8) | (b[q + 3] & 0xFF);
                if (pn != 0) {
                    programNumber = pn;
                    pmtPid = ppid;
                }
            }
        } else if (pid == pmtPid && pmtPacket == null && Ts.pusi(b, o)) {
            pmtPacket = Arrays.copyOfRange(b, o, o + Ts.PACKET);
            int p = o + Ts.payloadOffset(b, o);
            p += 1 + (b[p] & 0xFF);
            int sectionLength = ((b[p + 1] & 0x0F) << 8) | (b[p + 2] & 0xFF);
            int end = p + 3 + sectionLength - 4;
            pcrPid = ((b[p + 8] & 0x1F) << 8) | (b[p + 9] & 0xFF);
            int infoLen = ((b[p + 10] & 0x0F) << 8) | (b[p + 11] & 0xFF);
            int q = p + 12 + infoLen;
            while (q + 5 <= end) {
                int st = b[q] & 0xFF;
                int esPid = ((b[q + 1] & 0x1F) << 8) | (b[q + 2] & 0xFF);
                int esInfo = ((b[q + 3] & 0x0F) << 8) | (b[q + 4] & 0xFF);
                if ((st == 0x1B || st == 0x24 || st == 0x02) && videoPid < 0) {
                    videoPid = esPid;
                    videoStreamType = st;
                } else if ((st == 0x0F || st == 0x03 || st == 0x04 || st == 0x81) && audioPid < 0) {
                    audioPid = esPid;
                    audioStreamType = st;
                }
                q += 5 + esInfo;
            }
        }
        if (pid == pcrPid && Ts.hasPcr(b, o)) {
            if (pcrCount == pcrIdx.length) {
                pcrIdx = Arrays.copyOf(pcrIdx, pcrCount * 2);
                pcrVal = Arrays.copyOf(pcrVal, pcrCount * 2);
            }
            pcrIdx[pcrCount] = packet;
            pcrVal[pcrCount] = Ts.pcrBase(b, o);
            pcrCount++;
        }
        if (pid == videoPid && Ts.pusi(b, o)) {
            int ptsAt = Ts.pesPtsIndex(b, o);
            long pts = ptsAt >= 0 ? Ts.readTimestamp(b, ptsAt) : -1;
            if (firstVideoPts < 0 && pts >= 0) firstVideoPts = pts;
            if (Ts.randomAccess(b, o) && pts >= 0) {
                if (keyCount == keyIdx.length) {
                    keyIdx = Arrays.copyOf(keyIdx, keyCount * 2);
                    keyPts = Arrays.copyOf(keyPts, keyCount * 2);
                }
                keyIdx[keyCount] = packet;
                keyPts[keyCount] = pts;
                keyCount++;
            }
        }
    }

    public long firstPcr() {
        return pcrVal[0];
    }

    public int keyframeCount() {
        return keyCount;
    }

    public long keyframePacket(int i) {
        return keyIdx[i];
    }

    public long keyframePts(int i) {
        return keyPts[i];
    }

    public int pcrCount() {
        return pcrCount;
    }

    /** PCR (90 kHz) poslednjeg PCR paketa pre ili na indeksu paketa. */
    public long pcrAtOrBefore(long packet) {
        int i = Arrays.binarySearch(pcrIdx, packet);
        if (i < 0) i = -i - 2;
        if (i < 0) i = 0;
        return pcrVal[i];
    }

    /** Medijsko vreme (ms od početka fajla) paketa, po PCR-u. */
    public long mediaTimeMs(long packet) {
        return (pcrAtOrBefore(packet) - firstPcr()) / 90;
    }

    /** Poslednji ključni kadar čije je medijsko vreme ≤ positionMs (ili prvi ključni kadar). */
    public int keyframeAtOrBefore(long positionMs) {
        int best = 0;
        for (int i = 0; i < keyCount; i++) {
            if (mediaTimeMs(keyIdx[i]) <= positionMs) best = i;
            else break;
        }
        return best;
    }
}
