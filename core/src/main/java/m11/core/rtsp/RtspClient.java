package m11.core.rtsp;

import m11.core.platform.Diag;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * MW-06 RTSP Client (RFC 2326): kontrola jedne medijske sesije – DESCRIBE / SETUP / PLAY / TEARDOWN
 * (FR-007.02, FR-031.03). Jedna nit čita sa TCP veze: RTSP odgovore prosleđuje pozivaocu, a interleaved
 * RTP okvire ('$') direktno RTP prijemniku. Lokalni Pause/Resume ne koristi RTSP PAUSE (D10).
 */
public final class RtspClient implements AutoCloseable {
    public interface InterleavedListener {
        void onInterleaved(int channel, byte[] data, int off, int len);
    }

    public interface ConnectionListener {
        /** Veza je zatvorena ili prekinuta (sistemski događaj S); ne poziva se posle close(). */
        void onConnectionClosed(String reason);
    }

    public enum Transport { TCP_INTERLEAVED, UDP }

    private static final String TAG = "RTSP";
    private final URI uri;
    private final Diag diag;
    private final int timeoutMs;
    private Socket socket;
    private OutputStream out;
    private final Object writeLock = new Object();
    private final BlockingQueue<Object> responses = new LinkedBlockingQueue<>();
    private volatile InterleavedListener interleavedListener;
    private volatile ConnectionListener connectionListener;
    private volatile boolean closed = false;
    private int cseq = 1;
    private String session;
    private int sessionTimeoutSec = 60;
    private String controlUrl;

    public RtspClient(String url, Diag diag, int timeoutMs) {
        this.uri = URI.create(url);
        this.diag = diag;
        this.timeoutMs = timeoutMs;
    }

    public void setInterleavedListener(InterleavedListener l) {
        this.interleavedListener = l;
    }

    public void setConnectionListener(ConnectionListener l) {
        this.connectionListener = l;
    }

    public String url() {
        return uri.toString();
    }

    public String session() {
        return session;
    }

    public int sessionTimeoutSec() {
        return sessionTimeoutSec;
    }

    public void connect() throws IOException {
        int port = uri.getPort() > 0 ? uri.getPort() : 554;
        socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.setReceiveBufferSize(1 << 20);
        try {
            socket.connect(new InetSocketAddress(uri.getHost(), port), timeoutMs);
        } catch (IOException e) {
            socket.close();
            throw new RtspException("RTSP server " + uri.getHost() + ":" + port + " nije dostupan: " + e.getMessage(), e);
        }
        out = socket.getOutputStream();
        DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
        Thread reader = new Thread(() -> readLoop(in), "rtsp-reader");
        reader.setDaemon(true);
        reader.start();
    }

    /** DESCRIBE: proverava da SDP opisuje MPEG-TS preko RTP-a (PT 33) i određuje kontrolni URL toka. */
    public String describe() throws IOException {
        RtspResponse r = request("DESCRIBE", uri.toString(), "Accept: application/sdp");
        String sdp = r.body;
        if (!sdp.contains("MP2T/90000") && !sdp.matches("(?s).*m=video \\d+ RTP/AVP 33.*")) {
            throw new RtspException("SDP ne opisuje MPEG-TS (MP2T) tok", 415);
        }
        String base = r.header("Content-Base");
        if (base == null) base = uri.toString();
        if (!base.endsWith("/")) base += "/";
        String control = null;
        boolean inMedia = false;
        for (String line : sdp.split("\r?\n")) {
            if (line.startsWith("m=")) inMedia = true;
            if (inMedia && line.startsWith("a=control:")) control = line.substring(10).trim();
        }
        if (control == null || control.equals("*")) controlUrl = uri.toString();
        else if (control.startsWith("rtsp://")) controlUrl = control;
        else controlUrl = base + control;
        return sdp;
    }

    /** SETUP preko TCP interleaved (kanali 0-1). */
    public void setupInterleaved() throws IOException {
        setup("Transport: RTP/AVP/TCP;unicast;interleaved=0-1");
    }

    /** SETUP preko UDP-a: server šalje RTP na clientRtpPort. */
    public void setupUdp(int clientRtpPort) throws IOException {
        setup("Transport: RTP/AVP;unicast;client_port=" + clientRtpPort + "-" + (clientRtpPort + 1));
    }

    private void setup(String transport) throws IOException {
        if (controlUrl == null) describe();
        RtspResponse r = request("SETUP", controlUrl, transport);
        String s = r.header("Session");
        if (s == null) throw new RtspException("SETUP bez Session zaglavlja", r.status);
        String[] parts = s.split(";");
        session = parts[0].trim();
        for (String p : parts) {
            p = p.trim().toLowerCase(Locale.ROOT);
            if (p.startsWith("timeout=")) {
                try {
                    sessionTimeoutSec = Integer.parseInt(p.substring(8));
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    public void play() throws IOException {
        request("PLAY", uri.toString(), "Range: npt=now-");
    }

    /** Održavanje sesije (keep-alive), naročito za UDP transport. */
    public void keepAlive() throws IOException {
        request("GET_PARAMETER", uri.toString());
    }

    /** TEARDOWN + zatvaranje veze (FR-007.08). Greške pri zatvaranju se samo beleže. */
    @Override
    public void close() {
        if (closed) return;
        if (session != null && socket != null && !socket.isClosed()) {
            try {
                request("TEARDOWN", uri.toString());
            } catch (IOException e) {
                diag.w(TAG, "TEARDOWN nije uspeo: " + e.getMessage());
            }
        }
        closed = true;
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
    }

    public synchronized RtspResponse request(String method, String url, String... headers) throws IOException {
        if (socket == null || socket.isClosed()) throw new RtspException("RTSP veza nije otvorena", -1);
        int seq = cseq++;
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(url).append(" RTSP/1.0\r\n");
        sb.append("CSeq: ").append(seq).append("\r\n");
        sb.append("User-Agent: M11-IPTV/1.0\r\n");
        if (session != null) sb.append("Session: ").append(session).append("\r\n");
        for (String h : headers) sb.append(h).append("\r\n");
        sb.append("\r\n");
        synchronized (writeLock) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            long left = deadline - System.nanoTime();
            Object o;
            try {
                o = left > 0 ? responses.poll(left, TimeUnit.NANOSECONDS) : null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RtspException(method + " prekinut", e);
            }
            if (o == null) throw new RtspException(method + ": istek roka od " + timeoutMs + " ms", 408);
            if (o instanceof IOException) throw new RtspException(method + ": veza prekinuta", (IOException) o);
            RtspResponse r = (RtspResponse) o;
            if (r.cseq() != seq) continue; // zakasneli odgovor na raniji zahtev
            diag.i(TAG, method + " " + url + " → " + r.status + " " + r.reason);
            if (r.status != 200) throw new RtspException(method + " → " + r.status + " " + r.reason, r.status);
            return r;
        }
    }

    private void readLoop(DataInputStream in) {
        byte[] frame = new byte[65536];
        try {
            while (true) {
                int b = in.readUnsignedByte();
                if (b == '$') {
                    int ch = in.readUnsignedByte();
                    int len = in.readUnsignedShort();
                    in.readFully(frame, 0, len);
                    InterleavedListener l = interleavedListener;
                    if (l != null) l.onInterleaved(ch, frame, 0, len);
                    continue;
                }
                ByteArrayOutputStream head = new ByteArrayOutputStream();
                head.write(b);
                while (true) {
                    head.write(in.readUnsignedByte());
                    byte[] h = head.toByteArray();
                    int n = h.length;
                    if (n >= 4 && h[n - 4] == '\r' && h[n - 3] == '\n' && h[n - 2] == '\r' && h[n - 1] == '\n') break;
                    if (n > 32_768) throw new IOException("predugačko RTSP zaglavlje");
                }
                String[] lines = head.toString(StandardCharsets.UTF_8.name()).split("\r\n");
                String[] status = lines[0].split(" ", 3);
                if (status.length < 2 || !status[0].startsWith("RTSP/")) continue; // zahtev servera – ignoriše se
                RtspResponse r = new RtspResponse(Integer.parseInt(status[1]), status.length > 2 ? status[2] : "");
                for (int i = 1; i < lines.length; i++) {
                    int c = lines[i].indexOf(':');
                    if (c > 0) r.headers.put(lines[i].substring(0, c).trim(), lines[i].substring(c + 1).trim());
                }
                String cl = r.header("Content-Length");
                if (cl != null) {
                    byte[] body = new byte[Integer.parseInt(cl.trim())];
                    in.readFully(body);
                    r.body = new String(body, StandardCharsets.UTF_8);
                }
                responses.add(r);
            }
        } catch (IOException e) {
            responses.add(e);
            if (!closed) {
                diag.w(TAG, "veza sa " + uri.getHost() + " zatvorena: " + e.getMessage());
                ConnectionListener l = connectionListener;
                if (l != null) l.onConnectionClosed(String.valueOf(e.getMessage()));
            }
        }
    }
}
