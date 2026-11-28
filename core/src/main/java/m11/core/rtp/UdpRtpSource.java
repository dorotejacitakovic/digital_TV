package m11.core.rtp;

import m11.core.platform.Diag;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;

/**
 * UDP transport za RTP (alternativa interleaved TCP-u, odgovori tačka 10). Vezuje se na paran port (RTP),
 * a sledeći neparan je predviđen za RTCP (ne koristi se). U emulatoru zahteva preusmeravanje porta (adb emu redir).
 */
public final class UdpRtpSource implements AutoCloseable {
    private final DatagramSocket socket;
    private final RtpReceiver receiver;
    private final Diag diag;
    private volatile boolean running = true;

    public UdpRtpSource(int port, RtpReceiver receiver, Diag diag) throws SocketException {
        this.socket = port > 0 ? new DatagramSocket(port) : bindEven();
        this.socket.setReceiveBufferSize(4 << 20);
        this.receiver = receiver;
        this.diag = diag;
        Thread t = new Thread(this::loop, "rtp-udp-" + socket.getLocalPort());
        t.setDaemon(true);
        t.start();
    }

    private static DatagramSocket bindEven() throws SocketException {
        for (int i = 0; i < 20; i++) {
            DatagramSocket s = new DatagramSocket(0);
            if (s.getLocalPort() % 2 == 0) return s;
            s.close();
        }
        return new DatagramSocket(0);
    }

    public int port() {
        return socket.getLocalPort();
    }

    private void loop() {
        byte[] buf = new byte[65536];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (running) {
            try {
                socket.receive(p);
                receiver.onRtpPacket(buf, 0, p.getLength());
            } catch (IOException e) {
                if (running) diag.w("RTP", "UDP prijem prekinut: " + e.getMessage());
                return;
            }
        }
    }

    @Override
    public void close() {
        running = false;
        socket.close();
    }
}
