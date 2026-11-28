package m11.core.model;

/** Kvalitet RTP isporuke (HLR-031, D04). */
public enum Quality {
    LOW, MEDIUM, HIGH;

    public static Quality parse(String s) {
        for (Quality q : values()) if (q.name().equalsIgnoreCase(s)) return q;
        return null;
    }
}
