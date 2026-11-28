package m11.core.rtsp;

import java.util.Map;
import java.util.TreeMap;

/** RTSP odgovor: status, zaglavlja i telo (npr. SDP). */
public final class RtspResponse {
    public final int status;
    public final String reason;
    public final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    public String body = "";

    RtspResponse(int status, String reason) {
        this.status = status;
        this.reason = reason;
    }

    public String header(String name) {
        return headers.get(name);
    }

    public int cseq() {
        String c = header("CSeq");
        try {
            return c == null ? -1 : Integer.parseInt(c.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
