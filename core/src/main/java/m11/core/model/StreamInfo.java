package m11.core.model;

import m11.core.ts.PatTable;
import m11.core.ts.PmtTable;

/**
 * Tehnički podaci aktivnog toka za tehnički panel (MW-12, API 9.8 StreamInfo; FR-041, US-023/024).
 * pat/pmt su rezultati sopstvenog parsera; null dok nisu primljeni.
 */
public final class StreamInfo {
    public enum PsiState { WAITING, RECEIVED, TIMEOUT }

    public final String serviceId;
    public final Quality quality;
    public final PsiState psiState;
    public final PatTable pat;
    public final PmtTable pmt;
    /** program_number iz kataloga (REST) za proveru ugovora identiteta (FR-040.03). */
    public final int expectedProgramNumber;
    public final boolean programMismatch;
    public final int crcErrors;
    // Prijem i bafer (US-024, t. 2)
    public final long rtpPackets;
    public final long rtpLost;
    public final long bitrateBps;
    public final long bufferedMs;
    public final long bufferCapacityMs;

    public StreamInfo(String serviceId, Quality quality, PsiState psiState, PatTable pat, PmtTable pmt,
                      int expectedProgramNumber, int crcErrors, long rtpPackets, long rtpLost, long bitrateBps,
                      long bufferedMs, long bufferCapacityMs) {
        this.serviceId = serviceId;
        this.quality = quality;
        this.psiState = psiState;
        this.pat = pat;
        this.pmt = pmt;
        this.expectedProgramNumber = expectedProgramNumber;
        this.programMismatch = pmt != null && expectedProgramNumber > 0 && pmt.programNumber != expectedProgramNumber;
        this.crcErrors = crcErrors;
        this.rtpPackets = rtpPackets;
        this.rtpLost = rtpLost;
        this.bitrateBps = bitrateBps;
        this.bufferedMs = bufferedMs;
        this.bufferCapacityMs = bufferCapacityMs;
    }

    /** Tekst stanja za panel (t. 22). */
    public String psiStateText() {
        switch (psiState) {
            case WAITING: return "Čekam PAT/PMT…";
            case TIMEOUT: return "PAT/PMT nisu primljeni";
            default: return programMismatch ? "program_number ne odgovara katalogu" : "PAT/PMT primljeni";
        }
    }
}
