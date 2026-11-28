package m11.server;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Minimalni RTSP klijent za testove servera (interleaved TCP). */
final class RtspTestClient implements AutoCloseable {
    final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private int cseq = 1;
    String session;
    final List<byte[]> rtp = new ArrayList<>();

    RtspTestClient(int port) throws IOException {
        socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(5000);
        in = new DataInputStream(socket.getInputStream());
        out = socket.getOutputStream();
    }

    static final class Response {
        int code;
        String head;
        String body = "";

        String header(String name) {
            for (String l : head.split("\r\n")) {
                if (l.toLowerCase().startsWith(name.toLowerCase() + ":")) return l.substring(name.length() + 1).trim();
            }
            return null;
        }
    }

    Response request(String method, String url, String... headers) throws IOException {
        StringBuilder sb = new StringBuilder(method + " " + url + " RTSP/1.0\r\nCSeq: " + (cseq++) + "\r\n");
        if (session != null) sb.append("Session: ").append(session).append("\r\n");
        for (String h : headers) sb.append(h).append("\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
        while (true) {
            int b = in.readUnsignedByte();
            if (b == '$') {
                readFrame();
                continue;
            }
            ByteArrayOutputStream h = new ByteArrayOutputStream();
            h.write(b);
            while (true) {
                h.write(in.readUnsignedByte());
                byte[] a = h.toByteArray();
                int n = a.length;
                if (n >= 4 && a[n - 4] == '\r' && a[n - 3] == '\n' && a[n - 2] == '\r' && a[n - 1] == '\n') break;
            }
            Response r = new Response();
            r.head = h.toString(StandardCharsets.UTF_8);
            r.code = Integer.parseInt(r.head.split(" ")[1]);
            String cl = r.header("Content-Length");
            if (cl != null) {
                byte[] body = new byte[Integer.parseInt(cl)];
                in.readFully(body);
                r.body = new String(body, StandardCharsets.UTF_8);
            }
            String s = r.header("Session");
            if (s != null) session = s.split(";")[0];
            return r;
        }
    }

    private void readFrame() throws IOException {
        in.readUnsignedByte();
        int len = in.readUnsignedShort();
        byte[] p = new byte[len];
        in.readFully(p);
        rtp.add(p);
    }

    /** Čita interleaved RTP okvire tokom durationMs. */
    void receive(long durationMs) throws IOException {
        long end = System.currentTimeMillis() + durationMs;
        while (System.currentTimeMillis() < end) {
            int b = in.readUnsignedByte();
            if (b != '$') throw new IOException("očekivan interleaved okvir, dobijeno " + b);
            readFrame();
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
