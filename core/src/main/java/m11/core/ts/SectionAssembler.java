package m11.core.ts;

import java.util.Arrays;

/**
 * Sastavlja PSI sekcije iz TS paketa jednog PID-a (FR-038.02, FR-039.02): pointer_field, sekcije koje se
 * prostiru kroz više paketa, više sekcija u jednom paketu, stuffing 0xFF. Pri prekidu continuity_counter-a
 * nedovršena sekcija se odbacuje (ne sme se spojiti sa delom druge sekcije).
 */
public final class SectionAssembler {
    public interface Sink {
        void onSection(byte[] section, int length);
    }

    private static final int MAX_SECTION = 4096; // PSI sekcija je najviše 1024 B (PAT/PMT), privatne do 4096
    private final Sink sink;
    private final byte[] buf = new byte[MAX_SECTION + TsPacket.SIZE];
    private int fill = 0;
    private boolean collecting = false;
    private int lastCc = -1;
    private int ccErrors = 0;

    public SectionAssembler(Sink sink) {
        this.sink = sink;
    }

    public int ccErrors() {
        return ccErrors;
    }

    public void reset() {
        fill = 0;
        collecting = false;
        lastCc = -1;
    }

    public void push(byte[] b, int o) {
        if (TsPacket.transportError(b, o)) {
            reset();
            return;
        }
        int po = TsPacket.payloadOffset(b, o);
        if (po < 0) return;
        int cc = TsPacket.continuityCounter(b, o);
        if (lastCc >= 0 && cc != ((lastCc + 1) & 0x0F)) {
            if (cc == lastCc) return; // duplikat paketa
            ccErrors++;
            fill = 0;
            collecting = false;
        }
        lastCc = cc;
        int p = o + po;
        int end = o + TsPacket.SIZE;
        if (TsPacket.payloadUnitStart(b, o)) {
            int pointer = b[p] & 0xFF;
            p++;
            if (collecting && p + pointer <= end) {
                append(b, p, pointer); // kraj prethodne sekcije
                drain();
            }
            p += pointer;
            fill = 0;
            collecting = true;
        } else if (!collecting) {
            return; // čekamo početak sekcije
        }
        if (p < end) append(b, p, end - p);
        drain();
    }

    private void append(byte[] b, int off, int len) {
        if (fill + len > buf.length) {
            fill = 0;
            collecting = false;
            return;
        }
        System.arraycopy(b, off, buf, fill, len);
        fill += len;
    }

    /** Izdvaja sve kompletne sekcije iz akumuliranog sadržaja. */
    private void drain() {
        int pos = 0;
        while (true) {
            if (fill - pos < 1) break;
            if ((buf[pos] & 0xFF) == 0xFF) { // stuffing: ostatak paketa nije sekcija
                pos = fill;
                collecting = false;
                break;
            }
            if (fill - pos < 3) break;
            int len = 3 + (((buf[pos + 1] & 0x0F) << 8) | (buf[pos + 2] & 0xFF));
            if (len > MAX_SECTION) {
                pos = fill;
                collecting = false;
                break;
            }
            if (fill - pos < len) break;
            sink.onSection(Arrays.copyOfRange(buf, pos, pos + len), len);
            pos += len;
        }
        if (pos > 0) {
            System.arraycopy(buf, pos, buf, 0, fill - pos);
            fill -= pos;
        }
        // Sekcija se završila tačno na kraju podataka: nova može početi samo u paketu sa PUSI.
        if (fill == 0) collecting = false;
    }
}
