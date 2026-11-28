package m11.server.rtsp;

import java.io.IOException;
import java.io.OutputStream;

/** RTP preko RTSP TCP veze: '$' + kanal + dužina (2 bajta) + RTP paket. */
final class TcpInterleavedSink implements RtpSink {
    private final OutputStream out;
    private final Object writeLock;
    private final int channel;
    private final byte[] header = new byte[4];

    TcpInterleavedSink(OutputStream out, Object writeLock, int channel) {
        this.out = out;
        this.writeLock = writeLock;
        this.channel = channel;
    }

    @Override
    public void send(byte[] rtp, int len) throws IOException {
        header[0] = '$';
        header[1] = (byte) channel;
        header[2] = (byte) (len >> 8);
        header[3] = (byte) len;
        synchronized (writeLock) {
            out.write(header);
            out.write(rtp, 0, len);
            out.flush();
        }
    }

    @Override
    public String describe() {
        return "TCP interleaved=" + channel;
    }

    @Override
    public void close() {
        // Utičnicu zatvara RTSP veza.
    }
}
