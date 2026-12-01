package m11.core.service;

import m11.core.json.Json;
import m11.core.model.EpgEvent;
import m11.core.model.Quality;
import m11.core.model.Service;
import m11.core.platform.Diag;
import m11.core.platform.Http;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * MW-04 REST Client: dobavlja servisni katalog i EPG od OTT MW REST servera (FR-006.01, FR-020.01) i prijavljuje
 * greške. Ugovor (odgovori t. 11): GET /api/services, GET /api/epg?from=&amp;to= (ISO-8601 UTC).
 * Pozivi su blokirajući i izvršavaju se van UI niti i van niti middleware-a.
 */
public final class RestClient {
    private static final String TAG = "REST";
    private final String baseUrl;
    private final Http http;
    private final int timeoutMs;
    private final Diag diag;

    public RestClient(String baseUrl, Http http, int timeoutMs, Diag diag) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.http = http;
        this.timeoutMs = timeoutMs;
        this.diag = diag;
    }

    private String get(String path) throws IOException {
        Http.Response r = http.get(baseUrl + path, timeoutMs);
        if (r.status != 200) throw new IOException("REST " + path + " → HTTP " + r.status);
        return r.body;
    }

    public List<Service> fetchServices() throws IOException {
        String body = get("/api/services");
        try {
            List<Service> out = new ArrayList<>();
            for (Object o : Json.arr(Json.parse(body))) {
                Map<String, Object> m = Json.obj(o);
                Map<Quality, String> loc = new EnumMap<>(Quality.class);
                Map<String, Object> streams = Json.obj(m.get("streams"));
                for (Quality q : Quality.values()) {
                    String u = Json.str(streams, q.name());
                    if (u != null) loc.put(q, u);
                }
                Object pn = m.get("programNumber");
                out.add(new Service(Json.reqStr(m, "id"), (int) Json.reqLong(m, "number"), Json.reqStr(m, "name"),
                        pn instanceof Number ? ((Number) pn).intValue() : -1, loc));
            }
            diag.i(TAG, "katalog: " + out.size() + " servisa");
            return out;
        } catch (IllegalArgumentException e) {
            throw new IOException("Neispravan odgovor /api/services: " + e.getMessage(), e);
        }
    }

    public List<EpgEvent> fetchEpg(long fromUtcMs, long toUtcMs) throws IOException {
        String body = get("/api/epg?from=" + Instant.ofEpochMilli(fromUtcMs) + "&to=" + Instant.ofEpochMilli(toUtcMs));
        try {
            List<EpgEvent> out = new ArrayList<>();
            for (Object o : Json.arr(Json.parse(body))) {
                Map<String, Object> m = Json.obj(o);
                out.add(new EpgEvent(Json.reqStr(m, "id"), Json.reqStr(m, "serviceId"), Json.reqStr(m, "title"),
                        Instant.parse(Json.reqStr(m, "start")).toEpochMilli(),
                        Instant.parse(Json.reqStr(m, "end")).toEpochMilli(),
                        Json.str(m, "description"), Json.str(m, "image")));
            }
            diag.i(TAG, "EPG: " + out.size() + " emisija");
            return out;
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
            throw new IOException("Neispravan odgovor /api/epg: " + e.getMessage(), e);
        }
    }
}
