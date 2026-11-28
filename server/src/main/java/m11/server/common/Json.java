package m11.server.common;

/** Minimalni JSON pisač (bez spoljnih biblioteka). */
public final class Json {
    private final StringBuilder sb = new StringBuilder();
    private boolean needComma = false;

    public Json beginObject() { comma(); sb.append('{'); needComma = false; return this; }
    public Json endObject() { sb.append('}'); needComma = true; return this; }
    public Json beginArray() { comma(); sb.append('['); needComma = false; return this; }
    public Json endArray() { sb.append(']'); needComma = true; return this; }

    public Json name(String n) {
        comma();
        string(n);
        sb.append(':');
        needComma = false;
        return this;
    }

    public Json value(String v) {
        comma();
        if (v == null) sb.append("null"); else string(v);
        needComma = true;
        return this;
    }

    public Json value(long v) {
        comma();
        sb.append(v);
        needComma = true;
        return this;
    }

    public Json field(String n, String v) { return name(n).value(v); }
    public Json field(String n, long v) { return name(n).value(v); }

    private void comma() {
        if (needComma) sb.append(',');
    }

    private void string(String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c);
            }
        }
        sb.append('"');
    }

    @Override
    public String toString() {
        return sb.toString();
    }
}
