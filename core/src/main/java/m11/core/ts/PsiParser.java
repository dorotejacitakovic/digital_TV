package m11.core.ts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MW-11 PSI parser – sopstveno parsiranje PAT i PMT iz primljenog MPEG-TS toka (HLR-038, HLR-039, D25).
 * Parser je na metadata putanji i ne upravlja dekoderom (TR-005): dobija kopiju TS paketa od RTP prijemnika
 * nezavisno od reprodukcije, pa radi i tokom lokalne pauze. Neispravne sekcije (CRC, sintaksa) se odbacuju i broje.
 * Nije thread-safe; poziva se iz jedne niti (nit prijema).
 */
public final class PsiParser {
    public interface Listener {
        void onPat(PatTable pat);

        void onPmt(PmtTable pmt);

        default void onSectionError(String reason) {
        }
    }

    private final Listener listener;
    private final SectionAssembler patAssembler;
    private SectionAssembler pmtAssembler;
    private int pmtPid = -1;
    private int expectedProgram = -1;
    private PatTable pat;
    private PmtTable pmt;
    private int crcErrors;
    private int syntaxErrors;
    private long packets;

    public PsiParser(Listener listener) {
        this.listener = listener;
        this.patAssembler = new SectionAssembler(this::onPatSection);
    }

    /** program_number koji se očekuje prema katalogu (REST); -1 = prvi program iz PAT-a (SPTS). */
    public void setExpectedProgram(int programNumber) {
        this.expectedProgram = programNumber;
    }

    /** Briše tabele prethodnog toka (FR-040.05); poziva se pri promeni servisa ili kvaliteta. */
    public void reset() {
        patAssembler.reset();
        pmtAssembler = null;
        pmtPid = -1;
        pat = null;
        pmt = null;
    }

    public PatTable pat() {
        return pat;
    }

    public PmtTable pmt() {
        return pmt;
    }

    public int crcErrors() {
        return crcErrors;
    }

    public int syntaxErrors() {
        return syntaxErrors;
    }

    public int ccErrors() {
        return patAssembler.ccErrors() + (pmtAssembler != null ? pmtAssembler.ccErrors() : 0);
    }

    public long packetsSeen() {
        return packets;
    }

    /** Prima niz celih TS paketa (dužina umnožak 188). Paketi bez sync bajta se preskaču. */
    public void feed(byte[] b, int off, int len) {
        for (int o = off; o + TsPacket.SIZE <= off + len; o += TsPacket.SIZE) {
            if (!TsPacket.sync(b, o)) continue;
            packets++;
            int pid = TsPacket.pid(b, o);
            if (pid == TsPacket.PID_PAT) {
                patAssembler.push(b, o); // FR-038.01
            } else if (pid == pmtPid && pmtAssembler != null) {
                pmtAssembler.push(b, o); // FR-039.01
            }
        }
    }

    private boolean checkSection(byte[] s, int len, int tableId, String name) {
        if ((s[0] & 0xFF) != tableId) return false; // druga tabela na istom PID-u
        if ((s[1] & 0x80) == 0 || len < 12) {
            syntaxErrors++;
            listener.onSectionError(name + ": neispravna sintaksa sekcije");
            return false;
        }
        if (!Crc32Mpeg.valid(s, 0, len)) {
            crcErrors++;
            listener.onSectionError(name + ": pogrešan CRC_32, sekcija odbačena");
            return false;
        }
        return (s[5] & 0x01) != 0; // current_next_indicator
    }

    private void onPatSection(byte[] s, int len) {
        if (!checkSection(s, len, 0x00, "PAT")) return;
        int tsid = ((s[3] & 0xFF) << 8) | (s[4] & 0xFF);
        int version = (s[5] >> 1) & 0x1F;
        if (pat != null && pat.version == version && pat.transportStreamId == tsid) return; // ponovljena tabela
        Map<Integer, Integer> programs = new LinkedHashMap<>();
        int nit = -1;
        for (int q = 8; q + 4 <= len - 4; q += 4) {
            int pn = ((s[q] & 0xFF) << 8) | (s[q + 1] & 0xFF);       // FR-038.03
            int pid = ((s[q + 2] & 0x1F) << 8) | (s[q + 3] & 0xFF);  // FR-038.04
            if (pn == 0) nit = pid; else programs.put(pn, pid);
        }
        pat = new PatTable(tsid, version, programs, nit);
        Integer target = expectedProgram > 0 ? programs.get(expectedProgram) : null;
        if (target == null && !programs.isEmpty()) target = programs.values().iterator().next();
        if (target != null && target != pmtPid) {
            pmtPid = target;
            pmt = null;
            pmtAssembler = new SectionAssembler(this::onPmtSection);
        }
        listener.onPat(pat);
    }

    private void onPmtSection(byte[] s, int len) {
        if (!checkSection(s, len, 0x02, "PMT")) return;
        int program = ((s[3] & 0xFF) << 8) | (s[4] & 0xFF);          // FR-039.03
        int version = (s[5] >> 1) & 0x1F;
        if (pmt != null && pmt.version == version && pmt.programNumber == program) return;
        int pcrPid = ((s[8] & 0x1F) << 8) | (s[9] & 0xFF);            // FR-039.04
        int infoLen = ((s[10] & 0x0F) << 8) | (s[11] & 0xFF);
        int q = 12 + infoLen;
        int end = len - 4;
        List<PmtTable.Stream> streams = new ArrayList<>();
        while (q + 5 <= end) {
            int type = s[q] & 0xFF;                                   // FR-039.06
            int pid = ((s[q + 1] & 0x1F) << 8) | (s[q + 2] & 0xFF);   // FR-039.05
            int esInfo = ((s[q + 3] & 0x0F) << 8) | (s[q + 4] & 0xFF);
            streams.add(new PmtTable.Stream(type, pid));
            q += 5 + esInfo;
        }
        if (q != end) {
            syntaxErrors++;
            listener.onSectionError("PMT: dužine elementarnih tokova ne odgovaraju dužini sekcije");
            return;
        }
        pmt = new PmtTable(program, pmtPid, version, pcrPid, streams);
        listener.onPmt(pmt);
    }
}
