package m11.core.rtp;

/** Snimak statistike prijema za tehnički panel (US-024, odgovori tačka 2) i dijagnostiku. */
public final class RtpStats {
    public final long rtpPackets;
    public final long tsPackets;
    public final long bytes;
    public final long lostPackets;
    public final long duplicateOrLate;
    public final long malformed;
    public final boolean receiving;
    public final long bitrateBps;

    RtpStats(long rtpPackets, long tsPackets, long bytes, long lostPackets, long duplicateOrLate, long malformed,
             boolean receiving, long bitrateBps) {
        this.rtpPackets = rtpPackets;
        this.tsPackets = tsPackets;
        this.bytes = bytes;
        this.lostPackets = lostPackets;
        this.duplicateOrLate = duplicateOrLate;
        this.malformed = malformed;
        this.receiving = receiving;
        this.bitrateBps = bitrateBps;
    }

    @Override
    public String toString() {
        return "RTP " + rtpPackets + " (izgubljeno " + lostPackets + ", kasno/dupl. " + duplicateOrLate
                + ", neispravno " + malformed + "), TS " + tsPackets + ", " + bitrateBps / 1000 + " kb/s"
                + (receiving ? "" : ", NEMA PRIJEMA");
    }
}
