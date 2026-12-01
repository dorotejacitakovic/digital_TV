package m11.server.rtsp;

import m11.server.common.Channel;
import m11.server.common.Log;
import m11.server.common.Quality;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Jedna TCP veza RTSP klijenta: čita zahteve (i preskače interleaved RTCP okvire) i šalje odgovore. */
final class RtspConnection implements Runnable {
    private static final String TAG = "RTSP";
    private final RtspServer server;
    private final Socket socket;
    private OutputStream out;
    private final Object writeLock = new Object();

    RtspConnection(RtspServer server, Socket socket) {
        this.server = server;
        this.socket = socket;
    }

    void start() {
        Thread t = new Thread(this, "rtsp-conn-" + socket.getRemoteSocketAddress());
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void run() {
        Log.i(TAG, "nova veza " + socket.getRemoteSocketAddress());
        try (Socket s = socket) {
            InputStream in = new BufferedInputStream(s.getInputStream());
            out = s.getOutputStream();
            while (true) {
                Request req = readRequest(in);
                if (req == null) break;
                handle(req);
            }
        } catch (IOException e) {
            Log.i(TAG, "veza zatvorena: " + e.getMessage());
        } finally {
            server.connectionClosed(this);
            Log.i(TAG, "kraj veze " + socket.getRemoteSocketAddress());
        }
    }

    static final class Request {
        String method;
        String uri;
        final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

        String header(String name) {
            return headers.get(name);
        }
    }

    /** Čita sledeći RTSP zahtev; interleaved binarne okvire ('$') preskače. Vraća null na kraju toka. */
    private Request readRequest(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) return null;
            if (head.size() == 0 && b == '$') {
                in.read(); // kanal
                int len = (in.read() << 8) | in.read();
                in.skipNBytes(len);
                continue;
            }
            head.write(b);
            byte[] h = head.toByteArray();
            int n = h.length;
            if (n >= 4 && h[n - 4] == '\r' && h[n - 3] == '\n' && h[n - 2] == '\r' && h[n - 1] == '\n') break;
            if (n > 16_384) throw new IOException("predugačko zaglavlje");
        }
        String[] lines = head.toString(StandardCharsets.UTF_8).split("\r\n");
        Request r = new Request();
        String[] first = lines[0].split(" ");
        if (first.length < 3) throw new IOException("neispravan zahtev: " + lines[0]);
        r.method = first[0].toUpperCase(Locale.ROOT);
        r.uri = first[1];
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0) r.headers.put(lines[i].substring(0, c).trim(), lines[i].substring(c + 1).trim());
        }
        String cl = r.header("Content-Length");
        if (cl != null) in.skipNBytes(Integer.parseInt(cl.trim()));
        return r;
    }

    private void handle(Request r) throws IOException {
        Log.i(TAG, "→ " + r.method + " " + r.uri);
        switch (r.method) {
            case "OPTIONS":
                touch(r);
                reply(r, 200, "OK", headers("Public", "OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN, GET_PARAMETER"), null);
                break;
            case "DESCRIBE":
                describe(r);
                break;
            case "SETUP":
                setup(r);
                break;
            case "PLAY":
                play(r);
                break;
            case "TEARDOWN":
                teardown(r);
                break;
            case "GET_PARAMETER":
            case "SET_PARAMETER":
                touch(r);
                reply(r, 200, "OK", headers(), null);
                break;
            case "PAUSE":
                // Lokalni Pause klijenta ne šalje RTSP PAUSE (D10); server ga ne podržava.
                reply(r, 455, "Method Not Valid in This State", headers(), null);
                break;
            default:
                reply(r, 501, "Not Implemented", headers(), null);
        }
    }

    /** Rezultat parsiranja putanje: kanal i kvalitet. */
    private static final class Target {
        Channel channel;
        Quality quality;
    }

    private Target target(String uri) {
        try {
            String path = URI.create(uri).getPath();
            String[] seg = path.replaceAll("^/+", "").split("/");
            if (seg.length < 2) return null;
            Target t = new Target();
            t.channel = server.catalog.byId(seg[0]);
            t.quality = Quality.fromPathSegment(seg[1]);
            return (t.channel == null || t.quality == null) ? null : t;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void describe(Request r) throws IOException {
        Target t = target(r.uri);
        if (t == null) {
            reply(r, 404, "Not Found", headers(), null);
            return;
        }
        String host = socket.getLocalAddress().getHostAddress();
        String sdp = "v=0\r\n"
                + "o=- " + System.currentTimeMillis() + " 1 IN IP4 " + host + "\r\n"
                + "s=" + t.channel.name + " " + t.quality + "\r\n"
                + "i=M11 simulirani LIVE, program_number " + t.channel.programNumber + "\r\n"
                + "c=IN IP4 0.0.0.0\r\n"
                + "t=0 0\r\n"
                + "a=control:*\r\n"
                + "a=range:npt=now-\r\n"
                + "m=video 0 RTP/AVP 33\r\n"
                + "a=rtpmap:33 MP2T/90000\r\n"
                + "a=control:track0\r\n";
        String base = r.uri.endsWith("/") ? r.uri : r.uri + "/";
        reply(r, 200, "OK", headers("Content-Base", base, "Content-Type", "application/sdp"), sdp);
    }

    private void setup(Request r) throws IOException {
        Target t = target(r.uri);
        String transport = r.header("Transport");
        if (t == null) {
            reply(r, 404, "Not Found", headers(), null);
            return;
        }
        if (transport == null) {
            reply(r, 461, "Unsupported Transport", headers(), null);
            return;
        }
        if (r.header("Session") != null) {
            // Jedan tok po sesiji (SPTS po lokatoru); nova promena kvaliteta = nova sesija (make-before-break).
            reply(r, 459, "Aggregate Operation Not Allowed", headers(), null);
            return;
        }
        String id = server.newSessionId();
        RtpSink sink;
        String replyTransport;
        boolean interleaved;
        String tl = transport.toLowerCase(Locale.ROOT);
        if (tl.contains("rtp/avp/tcp") || tl.contains("interleaved")) {
            int ch = 0;
            String il = param(transport, "interleaved");
            if (il != null) ch = Integer.parseInt(il.split("-")[0]);
            sink = new TcpInterleavedSink(out, writeLock, ch);
            replyTransport = "RTP/AVP/TCP;unicast;interleaved=" + ch + "-" + (ch + 1);
            interleaved = true;
        } else {
            String cp = param(transport, "client_port");
            if (cp == null) {
                reply(r, 461, "Unsupported Transport", headers(), null);
                return;
            }
            int clientPort = Integer.parseInt(cp.split("-")[0]);
            UdpSink udp = new UdpSink(socket.getInetAddress(), clientPort);
            sink = udp;
            replyTransport = "RTP/AVP;unicast;client_port=" + clientPort + "-" + (clientPort + 1)
                    + ";server_port=" + udp.localPort() + "-" + (udp.localPort() + 1);
            interleaved = false;
        }
        RtspSession s = new RtspSession(id, t.channel, t.quality, sink, this, interleaved);
        server.sessions.put(id, s);
        Log.i(TAG, "SETUP " + s.label() + " " + sink.describe());
        reply(r, 200, "OK", headers("Transport", replyTransport,
                "Session", id + ";timeout=" + RtspServer.SESSION_TIMEOUT_MS / 1000), null);
    }

    private void play(Request r) throws IOException {
        RtspSession s = session(r);
        if (s == null) {
            reply(r, 454, "Session Not Found", headers(), null);
            return;
        }
        s.touch();
        if (s.streamer == null) {
            TsStreamer st = new TsStreamer(server.index(s.channel, s.quality), server.clockFor(s.channel), s.sink,
                    () -> server.inOutage(s.channel.id), s.label());
            s.streamer = st;
            String url = r.uri;
            // RTP-Info se šalje pre početka slanja da bi klijent znao početni seq.
            reply(r, 200, "OK", headers("Session", s.id, "Range", "npt=now-",
                    "RTP-Info", "url=" + url + ";seq=" + st.firstSeq + ";rtptime=" + st.firstRtpTime), null);
            st.start();
        } else {
            reply(r, 200, "OK", headers("Session", s.id, "Range", "npt=now-"), null);
        }
    }

    private void teardown(Request r) throws IOException {
        RtspSession s = session(r);
        if (s == null) {
            reply(r, 454, "Session Not Found", headers(), null);
            return;
        }
        server.removeSession(s.id);
        reply(r, 200, "OK", headers("Session", s.id), null);
    }

    private RtspSession session(Request r) {
        String h = r.header("Session");
        if (h == null) return null;
        return server.sessions.get(h.split(";")[0].trim());
    }

    private void touch(Request r) {
        RtspSession s = session(r);
        if (s != null) s.touch();
    }

    private static String param(String transport, String name) {
        for (String part : transport.split(";")) {
            part = part.trim();
            if (part.toLowerCase(Locale.ROOT).startsWith(name + "=")) return part.substring(name.length() + 1);
        }
        return null;
    }

    private static Map<String, String> headers(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private void reply(Request r, int code, String reason, Map<String, String> hdrs, String body) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("RTSP/1.0 ").append(code).append(' ').append(reason).append("\r\n");
        String cseq = r.header("CSeq");
        if (cseq != null) sb.append("CSeq: ").append(cseq).append("\r\n");
        sb.append("Server: M11-RTSP/1.0\r\n");
        for (Map.Entry<String, String> e : hdrs.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        if (body != null) sb.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
        sb.append("\r\n");
        synchronized (writeLock) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            out.write(bodyBytes);
            out.flush();
        }
        if (code >= 400) Log.w(TAG, "← " + code + " " + reason + " za " + r.method + " " + r.uri);
    }
}
