package m11.core.ts;

/** CRC-32/MPEG-2 za PSI sekcije (polinom 0x04C11DB7, početna vrednost 0xFFFFFFFF, bez refleksije). */
public final class Crc32Mpeg {
    private static final int[] TABLE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int c = i << 24;
            for (int k = 0; k < 8; k++) c = (c & 0x80000000) != 0 ? (c << 1) ^ 0x04C11DB7 : c << 1;
            TABLE[i] = c;
        }
    }

    private Crc32Mpeg() {}

    public static int compute(byte[] b, int off, int len) {
        int crc = 0xFFFFFFFF;
        for (int i = off; i < off + len; i++) crc = (crc << 8) ^ TABLE[((crc >>> 24) ^ b[i]) & 0xFF];
        return crc;
    }

    /** Sekcija sa uključenim CRC_32 poljem je ispravna ako CRC preko cele sekcije daje 0. */
    public static boolean valid(byte[] section, int off, int len) {
        return compute(section, off, len) == 0;
    }
}
