package m11.server.rtsp;

import m11.server.common.Channel;
import m11.server.common.Quality;

/** Jedna RTSP sesija: izabrani servis, kvalitet, transport i stanje isporuke. */
final class RtspSession {
    final String id;
    final Channel channel;
    final Quality quality;
    final RtpSink sink;
    final RtspConnection owner; // veza preko koje je sesija uspostavljena (bitno za interleaved TCP)
    final boolean interleaved;
    volatile long lastActivityMs = System.currentTimeMillis();
    volatile TsStreamer streamer;

    RtspSession(String id, Channel channel, Quality quality, RtpSink sink, RtspConnection owner, boolean interleaved) {
        this.id = id;
        this.channel = channel;
        this.quality = quality;
        this.sink = sink;
        this.owner = owner;
        this.interleaved = interleaved;
    }

    String label() {
        return channel.id + "/" + quality.pathSegment() + "#" + id;
    }

    void touch() {
        lastActivityMs = System.currentTimeMillis();
    }

    /** Zaustavlja isporuku i oslobađa resurse sesije (FR-003.03, FR-003.04). */
    void close() {
        TsStreamer s = streamer;
        if (s != null) s.stop();
        sink.close();
    }
}
