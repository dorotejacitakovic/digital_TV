package m11.core;

import m11.core.ts.Crc32Mpeg;
import m11.core.ts.TsPacket;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Generator sintetičkog SPTS-a za jedinične testove (bez FFmpeg-a). */
public final class SynthTs {
    public static final int PMT_PID = 0x1000, VIDEO_PID = 0x100, AUDIO_PID = 0x101, PROGRAM = 101;
    private final int[] cc = new int[8192];
    /** Redni broj paketa upisan u payload (za proveru integriteta pri čitanju). */
    public long serial = 0;

    public static byte[] section(int tableId, int idExt, int version, byte[] body) {
        int len = 5 + body.length + 4;
        byte[] s = new byte[3 + len];
        s[0] = (byte) tableId;
        s[1] = (byte) (0xB0 | (len >> 8));
        s[2] = (byte) len;
        s[3] = (byte) (idExt >> 8);
        s[4] = (byte) idExt;
        s[5] = (byte) (0xC1 | (version << 1));
        s[6] = 0;
        s[7] = 0;
        System.arraycopy(body, 0, s, 8, body.length);
        int crc = Crc32Mpeg.compute(s, 0, s.length - 4);
        s[s.length - 4] = (byte) (crc >> 24);
        s[s.length - 3] = (byte) (crc >> 16);
        s[s.length - 2] = (byte) (crc >> 8);
        s[s.length - 1] = (byte) crc;
        return s;
    }

    public static byte[] patSection(int version) {
        return section(0x00, 1, version, new byte[]{0, (byte) PROGRAM, (byte) (0xE0 | (PMT_PID >> 8)), (byte) PMT_PID});
    }

    /** PMT sa video (H.264) i audio (AAC) tokom; descriptorBytes uvećava sekciju (više paketa). */
    public static byte[] pmtSection(int version, int descriptorBytes) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0xE0 | (VIDEO_PID >> 8));
        b.write(VIDEO_PID);
        b.write(0xF0);
        b.write(0);
        b.write(0x1B);
        b.write(0xE0 | (VIDEO_PID >> 8));
        b.write(VIDEO_PID);
        b.write(0xF0 | (descriptorBytes >> 8));
        b.write(descriptorBytes);
        for (int i = 0; i < descriptorBytes; i++) b.write(i % 2 == 0 ? 0x05 : 0x00); // proizvoljni deskriptori
        b.write(0x0F);
        b.write(0xE0 | (AUDIO_PID >> 8));
        b.write(AUDIO_PID);
        b.write(0xF0);
        b.write(0);
        return section(0x02, PROGRAM, version, b.toByteArray());
    }

    /** Pakuje sekciju u TS pakete (pointer_field 0, stuffing 0xFF). */
    public byte[] packetizeSection(int pid, byte[] section) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pos = 0;
        boolean first = true;
        while (pos < section.length) {
            byte[] p = new byte[TsPacket.SIZE];
            Arrays.fill(p, (byte) 0xFF);
            header(p, pid, first, false);
            int o = 4;
            if (first) p[o++] = 0;
            int n = Math.min(TsPacket.SIZE - o, section.length - pos);
            System.arraycopy(section, pos, p, o, n);
            pos += n;
            first = false;
            out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }

    private void header(byte[] p, int pid, boolean pusi, boolean af) {
        p[0] = 0x47;
        p[1] = (byte) ((pusi ? 0x40 : 0) | (pid >> 8));
        p[2] = (byte) pid;
        p[3] = (byte) ((af ? 0x30 : 0x10) | (cc[pid]++ & 0x0F));
    }

    /**
     * Jedan video kadar: prvi paket nosi PCR (= pts), RAI ako je ključni kadar i PES zaglavlje sa PTS-om;
     * ukupno packets paketa. Payload nosi redni broj paketa.
     */
    public byte[] videoFrame(long pts, boolean key, int packets) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < packets; i++) {
            byte[] p = new byte[TsPacket.SIZE];
            int o;
            if (i == 0) {
                header(p, VIDEO_PID, true, true);
                p[4] = 7; // AF dužina
                p[5] = (byte) (0x10 | (key ? 0x40 : 0));
                long pcr = pts;
                p[6] = (byte) (pcr >> 25);
                p[7] = (byte) (pcr >> 17);
                p[8] = (byte) (pcr >> 9);
                p[9] = (byte) (pcr >> 1);
                p[10] = (byte) (((pcr & 1) << 7) | 0x7E);
                p[11] = 0;
                o = 12;
                byte[] pes = {0, 0, 1, (byte) 0xE0, 0, 0, (byte) 0x80, (byte) 0x80, 5,
                        (byte) (0x21 | ((pts >> 29) & 0x0E)), (byte) (pts >> 22), (byte) (((pts >> 14) & 0xFE) | 1),
                        (byte) (pts >> 7), (byte) (((pts << 1) & 0xFE) | 1)};
                System.arraycopy(pes, 0, p, o, pes.length);
                o += pes.length;
            } else {
                header(p, VIDEO_PID, false, false);
                o = 4;
            }
            long s = serial++;
            for (int k = 0; k < 8; k++) p[o + k] = (byte) (s >> (56 - 8 * k));
            out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }

    /** Tok od frames kadrova (25 fps, ključni svakih 25), počev od kadra firstFrame, uz PAT/PMT na svakih 5 kadrova. */
    public byte[] stream(long firstFrame, int frames, int packetsPerFrame) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (long f = firstFrame; f < firstFrame + frames; f++) {
            if (f % 5 == 0) {
                out.writeBytes(packetizeSection(0, patSection(0)));
                out.writeBytes(packetizeSection(PMT_PID, pmtSection(0, 0)));
            }
            out.writeBytes(videoFrame(90_000 + f * 3600, f % 25 == 0, packetsPerFrame));
        }
        return out.toByteArray();
    }
}
