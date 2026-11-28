package m11.server.rtsp;

import java.io.IOException;

/** Odredište RTP paketa jedne sesije: interleaved TCP (RFC 2326 §10.12) ili UDP. */
public interface RtpSink extends AutoCloseable {
    void send(byte[] rtp, int len) throws IOException;

    String describe();

    @Override
    void close();
}
