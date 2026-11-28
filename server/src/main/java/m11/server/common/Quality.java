package m11.server.common;

/** Tri kvaliteta isporuke za svaki servis (HLR-002, D04). */
public enum Quality {
    LOW(640, 360, 800_000),
    MEDIUM(1280, 720, 2_500_000),
    HIGH(1920, 1080, 5_000_000);

    public final int width;
    public final int height;
    public final int videoBitrate;

    Quality(int width, int height, int videoBitrate) {
        this.width = width;
        this.height = height;
        this.videoBitrate = videoBitrate;
    }

    /** Segment u RTSP putanji: low / medium / high. */
    public String pathSegment() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    public static Quality fromPathSegment(String s) {
        for (Quality q : values()) {
            if (q.pathSegment().equalsIgnoreCase(s)) return q;
        }
        return null;
    }
}
