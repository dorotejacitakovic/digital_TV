package m11.server;

import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.Log;
import m11.server.common.Quality;
import m11.server.rest.RestServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Testovi SRV-01 (HLR-004, HLR-005, FR-004.01–005.05). */
class RestServerTest {
    private RestServer rest;

    @BeforeEach
    void start() throws Exception {
        Log.setQuiet(true);
        List<Channel> chs = new ArrayList<>();
        String[] names = {"M11 Vesti", "M11 Sport", "M11 Film"};
        for (int i = 1; i <= 3; i++) {
            Map<Quality, String> f = new EnumMap<>(Quality.class);
            for (Quality q : Quality.values()) f.put(q, "ch" + i + "_" + q.pathSegment() + ".ts");
            chs.add(new Channel("ch" + i, i, names[i - 1], 100 + i, f));
        }
        rest = new RestServer(new ChannelCatalog(Paths.get("."), 600, 25, chs), 0, "rtsp://10.0.2.2:8554");
        rest.start();
    }

    @AfterEach
    void stop() {
        rest.stop();
    }

    private Object[] get(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + rest.port() + path).openConnection();
        int code = c.getResponseCode();
        byte[] body = (code < 400 ? c.getInputStream() : c.getErrorStream()).readAllBytes();
        return new Object[]{code, new String(body, StandardCharsets.UTF_8)};
    }

    @Test
    void servicesContainIdentityNumberNameAndLocators() throws Exception {
        Object[] r = get("/api/services");
        assertEquals(200, r[0]);
        String body = (String) r[1];
        for (int i = 1; i <= 3; i++) {
            assertTrue(body.contains("\"id\":\"ch" + i + "\""));
            assertTrue(body.contains("\"number\":" + i));
            assertTrue(body.contains("\"programNumber\":" + (100 + i)));
            assertTrue(body.contains("\"HIGH\":\"rtsp://10.0.2.2:8554/ch" + i + "/high\""));
        }
        assertTrue(body.contains("\"name\":\"M11 Sport\""));
    }

    @Test
    void singleServiceAndUnknownService() throws Exception {
        assertEquals(200, get("/api/services/ch2")[0]);
        assertEquals(404, get("/api/services/ch9")[0]);
    }

    @Test
    void epgIsOrderedNonOverlappingAndCoversNow() throws Exception {
        Instant now = Instant.now();
        Object[] r = get("/api/epg?serviceId=ch1&from=" + now.minusSeconds(3600) + "&to=" + now.plusSeconds(6 * 3600));
        assertEquals(200, r[0]);
        Matcher m = Pattern.compile("\"start\":\"([^\"]+)\",\"end\":\"([^\"]+)\"").matcher((String) r[1]);
        Instant prevEnd = null;
        boolean coversNow = false;
        int n = 0;
        while (m.find()) {
            Instant s = Instant.parse(m.group(1)), e = Instant.parse(m.group(2));
            assertTrue(e.isAfter(s));
            if (prevEnd != null) assertFalse(s.isBefore(prevEnd), "emisije se ne preklapaju i poređane su");
            if (!s.isAfter(now) && e.isAfter(now)) coversNow = true;
            prevEnd = e;
            n++;
        }
        assertTrue(n > 5);
        assertTrue(coversNow, "postoji tekuća emisija za kanal 1");
        assertTrue(((String) r[1]).contains("\"title\":\"Ekonomija danas\""), "emisija bez opisa postoji");
    }

    @Test
    void badIntervalAndSimulatedFailure() throws Exception {
        assertEquals(400, get("/api/epg?from=juce&to=sutra")[0]);
        assertEquals(200, get("/admin/fail?seconds=2")[0]);
        assertEquals(503, get("/api/services")[0]);
        Thread.sleep(2100);
        assertEquals(200, get("/api/services")[0]);
    }
}
