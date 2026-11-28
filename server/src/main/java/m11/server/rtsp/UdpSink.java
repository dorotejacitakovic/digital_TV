package m11.server.rtsp;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;

/** RTP preko UDP-a ka client_port klijenta. */
final class UdpSink implements RtpSink {
    private final DatagramSocket socket;
    private final InetSocketAddress target;

    UdpSink(InetAddress clientAddress, int clientPort) throws IOException {
        this.socket = new DatagramSocket();
        this.socket.setSendBufferSize(1 << 20);
        this.target = new InetSocketAddress(clientAddress, clientPort);
    }

    int localPort() {
        return socket.getLocalPort();
    }

    @Override
    public void send(byte[] rtp, int len) throws IOException {
        socket.send(new DatagramPacket(rtp, len, target));
    }

    @Override
    public String describe() {
        return "UDP → " + target;
    }

    @Override
    public void close() {
        socket.close();
    }
}
