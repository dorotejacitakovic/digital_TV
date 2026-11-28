package m11.server.rest;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.Json;
import m11.server.common.Log;
import m11.server.common.Quality;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * SRV-01 – OTT MW REST server: servisne informacije i EPG (HLR-004, HLR-005). Ne isporučuje medije (D08).
 *
 * <pre>
 * GET /api/services                       lista servisa sa lokatorima po kvalitetu
 * GET /api/services/{id}                  jedan servis (404 ako ne postoji)
 * GET /api/epg?from=ISO&amp;to=ISO[&amp;serviceId=ch1]   emisije u intervalu (podrazumevano: od sada −1 h do +24 h)
 * GET /api/health                         provera dostupnosti
 * GET /admin/fail?seconds=N               simulira nedostupnost REST-a (503) N sekundi – za FR-043
 * </pre>
 */
public final class RestServer {
    private static final String TAG = "REST";
    private final ChannelCatalog catalog;
    private final int port;
    private final String rtspBase;
    private HttpServer http;
    private volatile long failUntil = 0;

    /** @param rtspBase npr. rtsp://10.0.2.2:8554 (adresa medijskog servera kako je vidi klijent) */
    public RestServer(ChannelCatalog catalog, int port, String rtspBase) {
        this.catalog = catalog;
        this.port = port;
        this.rtspBase = rtspBase;
    }

    public void start() throws IOException {
        http = HttpServer.create(new InetSocketAddress(port), 0);
        http.setExecutor(Executors.newFixedThreadPool(4));
        http.createContext("/api/services", this::services);
        http.createContext("/api/epg", this::epg);
        http.createContext("/api/health", ex -> send(ex, 200, "{\"status\":\"ok\"}"));
        http.createContext("/admin/fail", this::adminFail);
        http.start();
        Log.i(TAG, "OTT MW REST server sluša na portu " + port + " (lokatori: " + rtspBase + ")");
    }

    public int port() {
        return http.getAddress().getPort();
    }

    public void stop() {
        if (http != null) http.stop(0);
    }

    private boolean failing(HttpExchange ex) throws IOException {
        if (System.currentTimeMillis() < failUntil) {
            send(ex, 503, "{\"error\":\"SERVICE_UNAVAILABLE\",\"message\":\"Simulirana nedostupnost\"}");
            return true;
        }
        return false;
    }

    private void services(HttpExchange ex) throws IOException {
        if (!get(ex) || failing(ex)) return;
        String path = ex.getRequestURI().getPath();
        String rest = path.substring("/api/services".length()).replaceAll("^/+", "");
        if (rest.isEmpty()) {
            Json j = new Json().beginArray();
            for (Channel c : catalog.channels()) writeService(j, c);
            send(ex, 200, j.endArray().toString());
            return;
        }
        Channel c = catalog.byId(rest);
        if (c == null) {
            send(ex, 404, "{\"error\":\"NOT_FOUND\",\"message\":\"Nepoznat servis\"}");
            return;
        }
        send(ex, 200, writeService(new Json(), c).toString());
    }

    private Json writeService(Json j, Channel c) {
        j.beginObject()
                .field("id", c.id)
                .field("number", c.number)
                .field("name", c.name)
                .field("programNumber", c.programNumber)
                .name("streams").beginObject();
        for (Quality q : Quality.values()) j.field(q.name(), rtspBase + "/" + c.id + "/" + q.pathSegment());
        return j.endObject().endObject();
    }

    private void epg(HttpExchange ex) throws IOException {
        if (!get(ex) || failing(ex)) return;
        Map<String, String> q = query(ex);
        Instant now = Instant.now();
        Instant from, to;
        try {
            from = q.containsKey("from") ? Instant.parse(q.get("from")) : now.minus(Duration.ofHours(1));
            to = q.containsKey("to") ? Instant.parse(q.get("to")) : now.plus(Duration.ofHours(24));
        } catch (DateTimeParseException e) {
            send(ex, 400, "{\"error\":\"BAD_REQUEST\",\"message\":\"from/to moraju biti ISO-8601 UTC, npr. 2026-12-03T10:00:00Z\"}");
            return;
        }
        if (!to.isAfter(from) || Duration.between(from, to).toDays() > 7) {
            send(ex, 400, "{\"error\":\"BAD_REQUEST\",\"message\":\"Neispravan interval\"}");
            return;
        }
        String only = q.get("serviceId");
        Json j = new Json().beginArray();
        for (Channel c : catalog.channels()) {
            if (only != null && !only.equals(c.id)) continue;
            List<EpgGenerator.Event> events = EpgGenerator.events(c, from, to);
            for (EpgGenerator.Event e : events) {
                j.beginObject()
                        .field("id", e.id)
                        .field("serviceId", e.serviceId)
                        .field("title", e.title)
                        .field("start", e.start.toString())
                        .field("end", e.end.toString());
                if (e.description != null) j.field("description", e.description);
                j.endObject();
            }
        }
        send(ex, 200, j.endArray().toString());
    }

    private void adminFail(HttpExchange ex) throws IOException {
        int seconds = Integer.parseInt(query(ex).getOrDefault("seconds", "30"));
        failUntil = System.currentTimeMillis() + seconds * 1000L;
        Log.w(TAG, "SIMULIRANA NEDOSTUPNOST REST-a " + seconds + " s");
        send(ex, 200, "{\"failingForSeconds\":" + seconds + "}");
    }

    private static boolean get(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            send(ex, 405, "{\"error\":\"METHOD_NOT_ALLOWED\"}");
            return false;
        }
        return true;
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> m = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) return m;
        for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) {
                m.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8),
                        URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static void send(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        Log.i(TAG, ex.getRequestMethod() + " " + ex.getRequestURI() + " → " + code);
    }
}
