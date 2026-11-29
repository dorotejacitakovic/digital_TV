package m11.core.session;

import m11.core.model.Quality;
import m11.core.platform.Clock;
import m11.core.platform.Diag;
import m11.core.rtp.RtpReceiver;
import m11.core.rtp.TsSink;
import m11.core.rtp.UdpRtpSource;
import m11.core.rtsp.RtspClient;

import java.io.IOException;

/**
 * Jedna medijska ruta (RouteId, API 9.8): RTSP sesija (MW-06) + RTP prijem (MW-07) za jedan lokator, tj. jedan
 * servis u jednom kvalitetu. Session Manager (MW-05) pravi novu rutu pri promeni servisa ili kvaliteta i zatvara
 * staru (FR-007.08). Otvaranje je blokirajuće i poziva se van UI niti.
 */
public final class MediaRoute implements AutoCloseable {
    public final long routeId;
    public final String serviceId;
    public final Quality quality;
    public final String locator;
    private final RtspClient rtsp;
    private final RtpReceiver receiver;
    private UdpRtpSource udp;
    private volatile boolean closed;

    public MediaRoute(long routeId, String serviceId, Quality quality, String locator, Clock clock, Diag diag,
                      int rtspTimeoutMs, long lossTimeoutMs) {
        this.routeId = routeId;
        this.serviceId = serviceId;
        this.quality = quality;
        this.locator = locator;
        this.rtsp = new RtspClient(locator, diag, rtspTimeoutMs);
        this.receiver = new RtpReceiver(routeId, clock, diag, lossTimeoutMs);
    }

    public RtpReceiver receiver() {
        return receiver;
    }

    public RtspClient rtsp() {
        return rtsp;
    }

    public void addSink(TsSink sink) {
        receiver.addSink(sink);
    }

    /** DESCRIBE → SETUP → PLAY (FR-007.02/03); posle povratka RTP paketi teku ka prijemniku. */
    public void open(RtspClient.Transport transport) throws IOException {
        prepare(transport);
        start();
    }

    /** DESCRIBE → SETUP: proverava lokator i uspostavlja transport, bez početka isporuke. */
    public synchronized void prepare(RtspClient.Transport transport) throws IOException {
        if (closed) throw new IOException("Ruta je zatvorena");
        rtsp.connect();
        rtsp.describe();
        if (transport == RtspClient.Transport.UDP) {
            udp = new UdpRtpSource(0, receiver, Diag.NONE);
            rtsp.setupUdp(udp.port());
        } else {
            rtsp.setInterleavedListener((ch, data, off, len) -> {
                if (ch == 0) receiver.onRtpPacket(data, off, len); // kanal 1 bi bio RTCP
            });
            rtsp.setupInterleaved();
        }
    }

    /** PLAY: početak isporuke; potrošači (bafer, parser) moraju biti povezani pre poziva. */
    public synchronized void start() throws IOException {
        if (closed) throw new IOException("Ruta je zatvorena");
        receiver.start();
        rtsp.play();
    }

    public boolean hasSink(TsSink sink) {
        return receiver.hasSink(sink);
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        receiver.stop();
        rtsp.close();
        if (udp != null) udp.close();
    }

    @Override
    public String toString() {
        return "Ruta " + routeId + " " + serviceId + "/" + quality;
    }
}
