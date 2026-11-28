package m11.core;

import m11.core.ts.PatTable;
import m11.core.ts.PmtTable;
import m11.core.ts.PsiParser;
import m11.core.ts.StreamTypes;
import m11.core.ts.TsPacket;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Jedinični testovi MW-11 (HLR-038, HLR-039, FR-038.01–039.06, NFR-036) nad sintetičkim sekcijama. */
class PsiParserTest {
    final List<PatTable> pats = new ArrayList<>();
    final List<PmtTable> pmts = new ArrayList<>();
    final List<String> errors = new ArrayList<>();
    final PsiParser parser = new PsiParser(new PsiParser.Listener() {
        @Override
        public void onPat(PatTable pat) {
            pats.add(pat);
        }

        @Override
        public void onPmt(PmtTable pmt) {
            pmts.add(pmt);
        }

        @Override
        public void onSectionError(String reason) {
            errors.add(reason);
        }
    });

    private void feed(byte[] ts) {
        parser.feed(ts, 0, ts.length);
    }

    @Test
    void parsesPatAndPmt() {
        SynthTs s = new SynthTs();
        feed(s.packetizeSection(0, SynthTs.patSection(0)));
        feed(s.packetizeSection(SynthTs.PMT_PID, SynthTs.pmtSection(0, 0)));
        assertEquals(1, pats.size());
        assertEquals(Integer.valueOf(SynthTs.PMT_PID), pats.get(0).programs.get(101), "FR-038.03/04");
        assertEquals(1, pmts.size());
        PmtTable p = pmts.get(0);
        assertEquals(101, p.programNumber, "FR-039.03");
        assertEquals(SynthTs.VIDEO_PID, p.pcrPid, "FR-039.04");
        assertEquals(2, p.streams.size());
        assertEquals(SynthTs.VIDEO_PID, p.streams.get(0).pid, "FR-039.05");
        assertEquals(0x1B, p.streams.get(0).streamType, "FR-039.06");
        assertEquals(StreamTypes.Kind.VIDEO, p.streams.get(0).kind(), "FR-041.08");
        assertEquals(StreamTypes.Kind.AUDIO, p.streams.get(1).kind());
        assertEquals("AAC (ADTS)", p.streams.get(1).typeName());
    }

    @Test
    void assemblesPmtSpanningSeveralPackets() {
        SynthTs s = new SynthTs();
        byte[] pmt = SynthTs.pmtSection(0, 400);
        byte[] ts = s.packetizeSection(SynthTs.PMT_PID, pmt);
        assertTrue(ts.length >= 3 * TsPacket.SIZE, "sekcija mora zauzeti više paketa");
        feed(s.packetizeSection(0, SynthTs.patSection(0)));
        feed(ts);
        assertEquals(1, pmts.size(), "FR-039.02: PMT sastavljen iz više paketa");
        assertEquals(2, pmts.get(0).streams.size());
    }

    @Test
    void rejectsSectionWithBadCrc() {
        SynthTs s = new SynthTs();
        byte[] pat = SynthTs.patSection(0);
        pat[10] ^= 0x01; // promena PMT PID-a bez ispravke CRC-a
        feed(s.packetizeSection(0, pat));
        assertTrue(pats.isEmpty());
        assertEquals(1, parser.crcErrors());
        assertFalse(errors.isEmpty());
    }

    @Test
    void repeatedTablesReportedOnceAndVersionChangeReportedAgain() {
        SynthTs s = new SynthTs();
        for (int i = 0; i < 5; i++) {
            feed(s.packetizeSection(0, SynthTs.patSection(0)));
            feed(s.packetizeSection(SynthTs.PMT_PID, SynthTs.pmtSection(0, 0)));
        }
        assertEquals(1, pats.size());
        assertEquals(1, pmts.size());
        feed(s.packetizeSection(SynthTs.PMT_PID, SynthTs.pmtSection(1, 0)));
        assertEquals(2, pmts.size());
        assertEquals(1, pmts.get(1).version);
    }

    @Test
    void handlesPointerFieldWithTailOfPreviousSection() {
        // PMT v0 se prostire kroz dva paketa; u drugom paketu pointer_field preskače njen kraj,
        // a odmah iza počinje PMT v1 (FR-039.02, ISO/IEC 13818-1 §2.4.4.2).
        SynthTs s = new SynthTs();
        feed(s.packetizeSection(0, SynthTs.patSection(0)));
        byte[] a = SynthTs.pmtSection(0, 300);
        byte[] b = SynthTs.pmtSection(1, 0);
        byte[] p1 = new byte[188];
        p1[0] = 0x47; p1[1] = 0x50; p1[2] = 0x00; p1[3] = 0x10; // PID 0x1000, PUSI
        p1[4] = 0;
        System.arraycopy(a, 0, p1, 5, 183);
        byte[] p2 = new byte[188];
        java.util.Arrays.fill(p2, (byte) 0xFF);
        p2[0] = 0x47; p2[1] = 0x50; p2[2] = 0x00; p2[3] = 0x11;
        int rest = a.length - 183;
        p2[4] = (byte) rest;
        System.arraycopy(a, 183, p2, 5, rest);
        System.arraycopy(b, 0, p2, 5 + rest, b.length);
        ByteArrayOutputStream ts = new ByteArrayOutputStream();
        ts.writeBytes(p1);
        ts.writeBytes(p2);
        feed(ts.toByteArray());
        assertEquals(2, pmts.size());
        assertEquals(0, pmts.get(0).version);
        assertEquals(1, pmts.get(1).version);
        assertEquals(0, parser.crcErrors());
    }

    @Test
    void ccDiscontinuityDropsPartialSection() {
        SynthTs s = new SynthTs();
        feed(s.packetizeSection(0, SynthTs.patSection(0)));
        byte[] pmt = s.packetizeSection(SynthTs.PMT_PID, SynthTs.pmtSection(0, 400));
        // izostavi srednji paket → nedovršena sekcija se ne sme proglasiti ispravnom
        byte[] broken = new byte[pmt.length - 188];
        System.arraycopy(pmt, 0, broken, 0, 188);
        System.arraycopy(pmt, 376, broken, 188, pmt.length - 376);
        feed(broken);
        assertTrue(pmts.isEmpty());
        assertTrue(parser.ccErrors() > 0);
    }

    @Test
    void resetForgetsPreviousStream() {
        SynthTs s = new SynthTs();
        feed(s.packetizeSection(0, SynthTs.patSection(0)));
        feed(s.packetizeSection(SynthTs.PMT_PID, SynthTs.pmtSection(0, 0)));
        parser.reset();
        assertNull(parser.pat(), "FR-040.05");
        assertNull(parser.pmt());
    }
}
