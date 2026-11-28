package rs.m11.iptv.player;

import java.io.IOException;

/** Pozicija čitanja je prepisana u Timeshift baferu (READ_EXPIRED). */
public final class BufferExpiredException extends IOException {
    public BufferExpiredException() {
        super("Pozicija čitanja je prepisana u Timeshift baferu");
    }
}
