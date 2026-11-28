package m11.core;

import m11.core.ts.Crc32Mpeg;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class Crc32MpegTest {
    @Test
    void knownCheckValue() {
        byte[] d = "123456789".getBytes(StandardCharsets.US_ASCII);
        assertEquals(0x0376E6E7, Crc32Mpeg.compute(d, 0, d.length), "CRC-32/MPEG-2 check vrednost");
    }

    @Test
    void sectionWithCrcValidates() {
        byte[] s = SynthTs.patSection(3);
        assertTrue(Crc32Mpeg.valid(s, 0, s.length));
        s[9] ^= 1;
        assertFalse(Crc32Mpeg.valid(s, 0, s.length));
    }
}
