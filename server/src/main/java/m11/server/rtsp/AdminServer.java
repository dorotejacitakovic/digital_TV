package m11.server.rtsp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import m11.server.common.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * Upravljački HTTP port medijskog servera za testove i demonstraciju (nije deo klijentskog ugovora):
 * GET /admin/outage?channel=ch1&amp;seconds=10 – prekid isporuke (FR-044/045); GET /admin/sessions – aktivne sesije.
 */
public final class AdminServer {
    private final RtspServer rtsp;
    private final int port;
    private HttpServer http;

    public AdminServer(RtspServer rtsp, int port) {
        this.rtsp = rtsp;
        this.port = port;
    }

    public void start() throws IOException {
        http = HttpServer.create(new InetSocketAddress(port), 0);
        http.createContext("/admin/outage", ex -> {
            String channel = param(ex, "channel", "all");
            int seconds = Integer.parseInt(param(ex, "seconds", "10"));
            rtsp.simulateOutage(channel, seconds);
            send(ex, "prekid isporuke: " + channel + " " + seconds + " s\n");
        });
        http.createContext("/admin/sessions", ex -> send(ex, String.join("\n", rtsp.describeSessions()) + "\n"));
        http.start();
        Log.i("ADMIN", "upravljački port medijskog servera: " + port);
    }

    public void stop() {
        if (http != null) http.stop(0);
    }

    private static String param(HttpExchange ex, String name, String def) {
        String q = ex.getRequestURI().getQuery();
        if (q == null) return def;
        for (String kv : q.split("&")) {
            if (kv.startsWith(name + "=")) return kv.substring(name.length() + 1);
        }
        return def;
    }

    private static void send(HttpExchange ex, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(200, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }
}
