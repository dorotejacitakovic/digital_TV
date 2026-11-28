package m11.server.media;

/**
 * Pomoćne funkcije za MPEG-TS pakete od 188 bajtova (ISO/IEC 13818-1) na serverskoj strani.
 * Server ih koristi za indeksiranje fajlova, tempiranje po PCR-u i prepisivanje vremenskih oznaka pri petlji.
 * (Sopstveni PAT/PMT parser klijenta nalazi se u modulu core – ovo je samo podrška simulaciji.)
 */
public final class Ts {
    public static final int PACKET = 188;
    public static final int SYNC = 0x47;
    public static final long PTS_MOD = 1L << 33;

    private Ts() {}

    public static int pid(byte[] b, int o) {
        return ((b[o + 1] & 0x1F) << 8) | (b[o + 2] & 0xFF);
    }

    public static boolean pusi(byte[] b, int o) {
        return (b[o + 1] & 0x40) != 0;
    }

    /** adaptation_field_control: 1 = samo payload, 2 = samo AF, 3 = AF + payload. */
    public static int afc(byte[] b, int o) {
        return (b[o + 3] >> 4) & 0x3;
    }

    public static boolean hasPayload(byte[] b, int o) {
        return (afc(b, o) & 0x1) != 0;
    }

    public static boolean hasAdaptation(byte[] b, int o) {
        return (afc(b, o) & 0x2) != 0;
    }

    public static void setCc(byte[] b, int o, int cc) {
        b[o + 3] = (byte) ((b[o + 3] & 0xF0) | (cc & 0x0F));
    }

    public static int cc(byte[] b, int o) {
        return b[o + 3] & 0x0F;
    }

    /** Pomeraj početka payload-a unutar paketa (relativno prema o), ili -1 ako nema payload-a. */
    public static int payloadOffset(byte[] b, int o) {
        if (!hasPayload(b, o)) return -1;
        int off = 4;
        if (hasAdaptation(b, o)) off += 1 + (b[o + 4] & 0xFF);
        return off < PACKET ? off : -1;
    }

    public static boolean hasPcr(byte[] b, int o) {
        return hasAdaptation(b, o) && (b[o + 4] & 0xFF) >= 7 && (b[o + 5] & 0x10) != 0;
    }

    public static boolean randomAccess(byte[] b, int o) {
        return hasAdaptation(b, o) && (b[o + 4] & 0xFF) >= 1 && (b[o + 5] & 0x40) != 0;
    }

    /** PCR baza (90 kHz, 33 bita). */
    public static long pcrBase(byte[] b, int o) {
        int p = o + 6;
        return ((long) (b[p] & 0xFF) << 25) | ((b[p + 1] & 0xFF) << 17) | ((b[p + 2] & 0xFF) << 9)
                | ((b[p + 3] & 0xFF) << 1) | ((b[p + 4] & 0x80) >> 7);
    }

    public static void setPcrBase(byte[] b, int o, long base) {
        base = Math.floorMod(base, PTS_MOD);
        int p = o + 6;
        b[p] = (byte) (base >> 25);
        b[p + 1] = (byte) (base >> 17);
        b[p + 2] = (byte) (base >> 9);
        b[p + 3] = (byte) (base >> 1);
        b[p + 4] = (byte) ((b[p + 4] & 0x7F) | ((base & 1) << 7));
    }

    /** Čita 33-bitnu PTS/DTS vrednost iz 5 bajtova PES zaglavlja. */
    public static long readTimestamp(byte[] b, int p) {
        return ((long) ((b[p] >> 1) & 0x07) << 30) | ((b[p + 1] & 0xFF) << 22) | (((b[p + 2] & 0xFF) >> 1) << 15)
                | ((b[p + 3] & 0xFF) << 7) | ((b[p + 4] & 0xFF) >> 1);
    }

    public static void writeTimestamp(byte[] b, int p, long ts) {
        ts = Math.floorMod(ts, PTS_MOD);
        int prefix = b[p] & 0xF0;
        b[p] = (byte) (prefix | ((ts >> 29) & 0x0E) | 0x01);
        b[p + 1] = (byte) (ts >> 22);
        b[p + 2] = (byte) (((ts >> 14) & 0xFE) | 0x01);
        b[p + 3] = (byte) (ts >> 7);
        b[p + 4] = (byte) (((ts << 1) & 0xFE) | 0x01);
    }

    /**
     * Ako paket započinje PES paket sa PTS/DTS, vraća pomeraj PTS polja (apsolutni indeks u nizu), inače -1.
     */
    public static int pesPtsIndex(byte[] b, int o) {
        if (!pusi(b, o)) return -1;
        int po = payloadOffset(b, o);
        if (po < 0 || po + 14 > PACKET) return -1;
        int p = o + po;
        if (b[p] != 0 || b[p + 1] != 0 || b[p + 2] != 1) return -1;
        int flags = (b[p + 7] >> 6) & 0x3;
        if ((flags & 0x2) == 0) return -1;
        return p + 9;
    }

    /** Da li PES zaglavlje ima i DTS (PTS_DTS_flags == 3). Pretpostavlja pesPtsIndex >= 0. */
    public static boolean pesHasDts(byte[] b, int o) {
        int p = o + payloadOffset(b, o);
        return ((b[p + 7] >> 6) & 0x3) == 3;
    }

    /** Dodaje delta (90 kHz) PCR-u, PTS-u i DTS-u paketa, ako postoje. */
    public static void shiftTimestamps(byte[] b, int o, long delta) {
        if (delta == 0) return;
        if (hasPcr(b, o)) setPcrBase(b, o, pcrBase(b, o) + delta);
        int pts = pesPtsIndex(b, o);
        if (pts >= 0) {
            writeTimestamp(b, pts, readTimestamp(b, pts) + delta);
            if (pesHasDts(b, o)) writeTimestamp(b, pts + 5, readTimestamp(b, pts + 5) + delta);
        }
    }
}
