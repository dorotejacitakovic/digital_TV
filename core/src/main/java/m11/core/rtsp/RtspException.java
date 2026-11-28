package m11.core.rtsp;

import java.io.IOException;

/** Greška RTSP sesije: mreža, istek roka ili neuspešan status odgovora. */
public final class RtspException extends IOException {
    public final int status;

    public RtspException(String message, int status) {
        super(message);
        this.status = status;
    }

    public RtspException(String message, Throwable cause) {
        super(message, cause);
        this.status = -1;
    }
}
