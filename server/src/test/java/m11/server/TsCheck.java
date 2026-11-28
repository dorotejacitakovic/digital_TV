package m11.server;

import m11.server.media.Ts;

import java.io.ByteArrayOutputStream;
import java.util.List;

/** Pomoćne provere nad RTP/TS podacima u testovima. */
final class TsCheck {
    private TsCheck() {}

    static byte[] tsFromRtp(List<byte[]> rtpPackets) {
        ByteArrayOutputStream ts = new ByteArrayOutputStream();
        for (byte[] p : rtpPackets) ts.write(p, 12, p.length - 12);
        return ts.toByteArray();
    }

    static int seq(byte[] rtp) {
        return ((rtp[2] & 0xFF) << 8) | (rtp[3] & 0xFF);
    }
}
