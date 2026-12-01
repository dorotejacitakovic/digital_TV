package m11.server;

import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.Log;
import m11.server.common.Quality;
import m11.server.rest.EpgGenerator;
import m11.server.rest.RestServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Kanali napravljeni iz stvarnih videa: emisija sa slikom u EPG-u, poravnata sa petljom kanala. */
class VideoChannelTest {
    private static final long EPOCH = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};

    @TempDir
    Path media;
    private ChannelCatalog catalog;
    private RestServer rest;

    @BeforeEach
    void start() throws Exception {
        Log.setQuiet(true);
        Map<Quality, String> f = new EnumMap<>(Quality.class);
        for (Quality q : Quality.values()) f.put(q, "ch1_" + q.pathSegment() + ".ts");
        Channel ch1 = new Channel("ch1", 1, "M11 Kuhinja", 101, f, 364, "Baklava", "Recept korak po korak.", "ch1.jpg");
        Files.write(media.resolve("ch1.jpg"), JPEG);
        Files.writeString(media.resolve("tajna.txt"), "ne sme da se servira");
        new ChannelCatalog(media, 364, 25, List.of(ch1)).save();
        catalog = ChannelCatalog.load(media);
        rest = new RestServer(catalog, 0, "rtsp://10.0.2.2:8554", EPOCH);
        rest.start();
    }

    @AfterEach
    void stop() {
        rest.stop();
    }

    private HttpURLConnection open(String path) throws Exception {
        return (HttpURLConnection) new URL("http://127.0.0.1:" + rest.port() + path).openConnection();
    }

    @Test
    void catalogKeepsShowAndLoopDuration() {
        Channel c = catalog.byId("ch1");
        assertEquals(364, c.durationSec);
        assertEquals(364, catalog.durationSecOf(c));
        assertEquals("Baklava", c.showTitle);
        assertEquals("Recept korak po korak.", c.showDescription);
        assertEquals("ch1.jpg", c.image);
    }

    @Test
    void showRepeatsExactlyWithTheLoop() {
        Channel c = catalog.byId("ch1");
        Instant from = Instant.ofEpochMilli(EPOCH + 1_000_000);
        List<EpgGenerator.Event> ev = EpgGenerator.showEvents(c, 364_000, EPOCH, from, from.plusSeconds(3600));
        assertFalse(ev.isEmpty());
        assertTrue(!ev.get(0).start.isAfter(from) && ev.get(0).end.isAfter(from), "prva emisija pokriva početak intervala");
        for (int i = 0; i < ev.size(); i++) {
            EpgGenerator.Event e = ev.get(i);
            assertEquals(0, (e.start.toEpochMilli() - EPOCH) % 364_000, "emisija počinje sa petljom videa");
            assertEquals(364_000, e.end.toEpochMilli() - e.start.toEpochMilli());
            assertEquals("Baklava", e.title);
            assertEquals("ch1.jpg", e.image);
            if (i > 0) assertEquals(ev.get(i - 1).end, e.start, "bez rupa i preklapanja");
        }
    }

    @Test
    void epgCarriesAbsoluteImageUrlThatServesTheImage() throws Exception {
        String from = Instant.ofEpochMilli(EPOCH + 3_600_000).toString();
        String to = Instant.ofEpochMilli(EPOCH + 7_200_000).toString();
        HttpURLConnection c = open("/api/epg?from=" + from + "&to=" + to);
        assertEquals(200, c.getResponseCode());
        String body = new String(c.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String url = "http://127.0.0.1:" + rest.port() + "/images/ch1.jpg";
        assertTrue(body.contains("\"title\":\"Baklava\""), body);
        assertTrue(body.contains("\"image\":\"" + url + "\""), body);

        HttpURLConnection img = (HttpURLConnection) new URL(url).openConnection();
        assertEquals(200, img.getResponseCode());
        assertEquals("image/jpeg", img.getContentType());
        assertArrayEquals(JPEG, img.getInputStream().readAllBytes());
    }

    @Test
    void onlyCatalogImagesAreServed() throws Exception {
        assertEquals(404, open("/images/tajna.txt").getResponseCode());
        assertEquals(404, open("/images/ch2.jpg").getResponseCode());
        assertEquals(404, open("/images/..%2Ftajna.txt").getResponseCode());
    }
}
