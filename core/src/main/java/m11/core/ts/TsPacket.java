package m11.core.ts;

/** Polja MPEG-TS zaglavlja (ISO/IEC 13818-1 §2.4.3.2); paket je 188 bajtova, PID 13 bita. */
public final class TsPacket {
    public static final int SIZE = 188;
    public static final int SYNC = 0x47;
    public static final int PID_PAT = 0x0000;
    public static final int PID_NULL = 0x1FFF;

    private TsPacket() {}

    public static boolean sync(byte[] b, int o) {
        return (b[o] & 0xFF) == SYNC;
    }

    public static boolean transportError(byte[] b, int o) {
        return (b[o + 1] & 0x80) != 0;
    }

    public static boolean payloadUnitStart(byte[] b, int o) {
        return (b[o + 1] & 0x40) != 0;
    }

    public static int pid(byte[] b, int o) {
        return ((b[o + 1] & 0x1F) << 8) | (b[o + 2] & 0xFF);
    }

    public static int continuityCounter(byte[] b, int o) {
        return b[o + 3] & 0x0F;
    }

    public static boolean hasAdaptationField(byte[] b, int o) {
        return (b[o + 3] & 0x20) != 0;
    }

    public static boolean hasPayload(byte[] b, int o) {
        return (b[o + 3] & 0x10) != 0;
    }

    /** Početak payload-a relativno prema o, ili -1 ako payload ne postoji ili je AF neispravan. */
    public static int payloadOffset(byte[] b, int o) {
        if (!hasPayload(b, o)) return -1;
        int off = 4;
        if (hasAdaptationField(b, o)) off += 1 + (b[o + 4] & 0xFF);
        return off < SIZE ? off : -1;
    }

    public static boolean hasPcr(byte[] b, int o) {
        return hasAdaptationField(b, o) && (b[o + 4] & 0xFF) >= 7 && (b[o + 5] & 0x10) != 0;
    }

    public static boolean randomAccessIndicator(byte[] b, int o) {
        return hasAdaptationField(b, o) && (b[o + 4] & 0xFF) >= 1 && (b[o + 5] & 0x40) != 0;
    }

    /** PCR baza u 90 kHz (33 bita); ekstenzija od 27 MHz se zanemaruje. */
    public static long pcrBase(byte[] b, int o) {
        int p = o + 6;
        return ((long) (b[p] & 0xFF) << 25) | ((b[p + 1] & 0xFF) << 17) | ((b[p + 2] & 0xFF) << 9)
                | ((b[p + 3] & 0xFF) << 1) | ((b[p + 4] & 0x80) >> 7);
    }

    /**
     * Ako paket započinje audio ili video PES paket (stream_id 0xC0–0xEF) sa PTS-om, vraća PTS (90 kHz), inače -1.
     * Playback Adapter po prvom takvom PTS-u preslikava poziciju playera na PTS toka.
     */
    public static long anyPesPts(byte[] b, int o) {
        if (!payloadUnitStart(b, o)) return -1;
        int po = payloadOffset(b, o);
        if (po < 0 || po + 14 > SIZE) return -1;
        int p = o + po;
        if (b[p] != 0 || b[p + 1] != 0 || b[p + 2] != 1) return -1;
        int streamId = b[p + 3] & 0xFF;
        if (streamId < 0xC0 || streamId > 0xEF) return -1;
        if (((b[p + 7] >> 6) & 0x2) == 0) return -1;
        int q = p + 9;
        return ((long) ((b[q] >> 1) & 0x07) << 30) | ((b[q + 1] & 0xFF) << 22) | (((b[q + 2] & 0xFF) >> 1) << 15)
                | ((b[q + 3] & 0xFF) << 7) | ((b[q + 4] & 0xFF) >> 1);
    }

    /**
     * Ako paket započinje video PES paket (stream_id 0xE0–0xEF) sa PTS-om, vraća PTS (90 kHz), inače -1.
     * Koristi se u baferu za nalaženje reproduktivnih pozicija i usklađivanje granice kvaliteta.
     */
    public static long videoPesPts(byte[] b, int o) {
        if (!payloadUnitStart(b, o)) return -1;
        int po = payloadOffset(b, o);
        if (po < 0 || po + 14 > SIZE) return -1;
        int p = o + po;
        if (b[p] != 0 || b[p + 1] != 0 || b[p + 2] != 1) return -1;
        int streamId = b[p + 3] & 0xFF;
        if (streamId < 0xE0 || streamId > 0xEF) return -1;
        if (((b[p + 7] >> 6) & 0x2) == 0) return -1;
        int q = p + 9;
        return ((long) ((b[q] >> 1) & 0x07) << 30) | ((b[q + 1] & 0xFF) << 22) | (((b[q + 2] & 0xFF) >> 1) << 15)
                | ((b[q + 3] & 0xFF) << 7) | ((b[q + 4] & 0xFF) >> 1);
    }
}
