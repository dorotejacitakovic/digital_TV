package m11.core.ts;

/** Nazivi stream_type vrednosti iz PMT-a (ISO/IEC 13818-1 tabela 2-34) za tehnički panel (FR-041.07/08). */
public final class StreamTypes {
    public enum Kind { VIDEO, AUDIO, OTHER }

    private StreamTypes() {}

    public static String name(int t) {
        switch (t) {
            case 0x01: return "MPEG-1 Video";
            case 0x02: return "MPEG-2 Video";
            case 0x03: return "MPEG-1 Audio";
            case 0x04: return "MPEG-2 Audio";
            case 0x06: return "PES private data";
            case 0x0F: return "AAC (ADTS)";
            case 0x11: return "AAC (LATM)";
            case 0x1B: return "H.264/AVC";
            case 0x24: return "H.265/HEVC";
            case 0x81: return "AC-3";
            case 0x87: return "E-AC-3";
            default: return String.format("0x%02X", t);
        }
    }

    public static Kind kind(int t) {
        switch (t) {
            case 0x01: case 0x02: case 0x10: case 0x1B: case 0x24: return Kind.VIDEO;
            case 0x03: case 0x04: case 0x0F: case 0x11: case 0x81: case 0x87: return Kind.AUDIO;
            default: return Kind.OTHER;
        }
    }
}
