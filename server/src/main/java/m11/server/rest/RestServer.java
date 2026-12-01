package m11.server.rest;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.EpgCatalog;
import m11.server.common.Json;
import m11.server.common.Log;
import m11.server.common.Quality;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * GET /images/{fajl}                     slika emisije (JPEG; adresa stiže u polju "image" emisije) – iz media/
 *                                         (video kanala) ili epg/slike (dodatne emisije iz EPG kataloga)
 * GET /api/health                         provera dostupnosti
 * GET /admin/fail?seconds=N               simulira nedostupnost REST-a (503) N sekundi – za FR-043
 * </pre>
 */
public final class RestServer {
    private static final String TAG = "REST";
    private final ChannelCatalog catalog;
    /** Dodatne emisije u vodiču (posle emisije koju kanal emituje). */
    private final EpgCatalog epgCatalog;
    private final int port;
    private final String rtspBase;
    /** Početak simuliranog programa – isti kao kod RTSP servera, da se emisije iz videa poklope sa slikom. */
    private final long epochMs;
    private HttpServer http;
    private volatile long failUntil = 0;

    /** @param rtspBase npr. rtsp://10.0.2.2:8554 (adresa medijskog servera kako je vidi klijent) */
    public RestServer(ChannelCatalog catalog, int port, String rtspBase) {
        this(catalog, port, rtspBase, EpgGenerator.defaultEpochMs());
    }

    public RestServer(ChannelCatalog catalog, int port, String rtspBase, long epochMs) {
        this(catalog, port, rtspBase, epochMs, EpgCatalog.empty());
    }

    public RestServer(ChannelCatalog catalog, int port, String rtspBase, long epochMs, EpgCatalog epgCatalog) {
        this.catalog = catalog;
        this.epgCatalog = epgCatalog;
        this.port = port;
        this.rtspBase = rtspBase;
        this.epochMs = epochMs;
    }

    public void start() throws IOException {
        http = HttpServer.create(new InetSocketAddress(port), 0);
        http.setExecutor(Executors.newFixedThreadPool(4));
        http.createContext("/api/services", this::services);
        http.createContext("/api/epg", this::epg);
        http.createContext("/images/", this::image);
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
        // Sadašnji trenutak klijenta: aplikacija traži EPG od (sada − 1 h), pa se tekuća emisija računa po satu
        // klijenta – i kad se sat emulatora razlikuje od sata servera, video emisija je u vodiču tekuća.
        Instant clientNow = q.containsKey("from") ? from.plus(Duration.ofHours(1)) : now;
        String only = q.get("serviceId");
        // Apsolutna adresa slike, onakva kakvom klijent vidi ovaj server (npr. http://10.0.2.2:8080 iz emulatora).
        String host = ex.getRequestHeaders().getFirst("Host");
        String imageBase = "http://" + (host == null || host.isBlank() ? "127.0.0.1:" + port() : host) + "/images/";
        Json j = new Json().beginArray();
        for (Channel c : catalog.channels()) {
            if (only != null && !only.equals(c.id)) continue;
            List<EpgGenerator.Event> events = c.showTitle != null
                    ? EpgGenerator.scheduleEvents(c, catalog.durationSecOf(c) * 1000L, epochMs,
                            epgCatalog.showsOf(c.id), from, to, clientNow)
                    : EpgGenerator.events(c, from, to);
            for (EpgGenerator.Event e : events) {
                j.beginObject()
                        .field("id", e.id)
                        .field("serviceId", e.serviceId)
                        .field("title", e.title)
                        .field("start", e.start.toString())
                        .field("end", e.end.toString());
                if (e.description != null) j.field("description", e.description);
                if (e.image != null) j.field("image", imageBase + URLEncoder.encode(e.image, StandardCharsets.UTF_8).replace("+", "%20"));
                j.endObject();
            }
        }
        send(ex, 200, j.endArray().toString());
    }

    /** Slika emisije; služe se samo slike iz kataloga (nema pristupa ostalim fajlovima). */
    private void image(HttpExchange ex) throws IOException {
        if (!get(ex) || failing(ex)) return;
        String name = ex.getRequestURI().getPath().substring("/images/".length());
        Path file = null;
        for (Channel c : catalog.channels()) {
            if (name.equals(c.image)) file = catalog.mediaDir.resolve(c.image);
        }
        if (file == null && epgCatalog.hasImage(name)) file = epgCatalog.imageDir.resolve(name);
        if (file == null || !Files.isRegularFile(file)) {
            send(ex, 404, "{\"error\":\"NOT_FOUND\",\"message\":\"Nepoznata slika\"}");
            return;
        }
        byte[] b = Files.readAllBytes(file);
        ex.getResponseHeaders().set("Content-Type", "image/jpeg");
        ex.getResponseHeaders().set("Cache-Control", "max-age=3600");
        ex.sendResponseHeaders(200, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        Log.i(TAG, "GET " + ex.getRequestURI() + " → 200 (" + b.length + " B)");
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
