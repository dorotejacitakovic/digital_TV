package m11.server;

import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.EpgCatalog;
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

    // ------------------------------------------------------------------ EPG katalog: dodatne emisije

    private static final String EPG_PROPS = String.join(System.lineSeparator(),
            "ch1.name=24Kitchen",
            "ch1.2.title=MasterChef",
            "ch1.2.minutes=60",
            "ch1.2.description=Kulinarsko takmičenje.",
            "ch1.2.image=Master Chef.jpg",
            "ch1.3.title=Priče iz kulinarske bašte",
            "ch1.3.minutes=30",
            "ch1.3.image=nema.jpg",
            "ch1.5.title=Preskočena – ne učitava se",
            "");

    private EpgCatalog epgCatalog(Path dir) throws Exception {
        Files.createDirectories(dir.resolve(EpgCatalog.IMAGE_DIR));
        Files.write(dir.resolve(EpgCatalog.IMAGE_DIR).resolve("Master Chef.jpg"), JPEG);
        Files.writeString(dir.resolve(EpgCatalog.FILE_NAME), EPG_PROPS, StandardCharsets.UTF_8);
        return EpgCatalog.load(dir);
    }

    @Test
    void epgCatalogLoadsShowsInOrderAndRenamesChannel(@TempDir Path epg) throws Exception {
        EpgCatalog e = epgCatalog(epg);
        List<EpgCatalog.Show> shows = e.showsOf("ch1");
        assertEquals(2, shows.size(), "emisije 2, 3 – bez preskakanja brojeva");
        assertEquals("MasterChef", shows.get(0).title);
        assertEquals(60, shows.get(0).minutes);
        assertEquals("Master Chef.jpg", shows.get(0).image);
        assertNull(shows.get(1).image, "slika koje nema u epg/slike se ne nudi klijentu");
        assertEquals("24Kitchen", e.rename(catalog).byId("ch1").name);
        assertEquals("Baklava", e.rename(catalog).byId("ch1").showTitle, "emisija kanala ostaje ista");
        assertTrue(EpgCatalog.load(epg.resolve("nema")).showsOf("ch1").isEmpty());
    }

    @Test
    void videoShowIsListedOnceAsCurrentThenExtras(@TempDir Path epg) throws Exception {
        EpgCatalog e = epgCatalog(epg);
        Channel c = catalog.byId("ch1");
        Instant now = Instant.ofEpochMilli(EPOCH + 5 * 3_600_000L + 123_456);
        List<EpgGenerator.Event> ev = EpgGenerator.scheduleEvents(c, 364_000, EPOCH, e.showsOf("ch1"),
                now.minusSeconds(3600), now.plusSeconds(24 * 3600), now);
        assertEquals(3, ev.size());
        EpgGenerator.Event show = ev.get(0);
        assertEquals("Baklava", show.title);
        assertEquals(1, ev.stream().filter(x -> x.title.equals("Baklava")).count(), "video emisija samo jednom");
        assertTrue(!show.start.isAfter(now) && show.end.isAfter(now), "video emisija je tekuća");
        long block = show.end.toEpochMilli() - show.start.toEpochMilli();
        assertEquals(0, block % 364_000, "blok je ceo broj petlji videa");
        assertEquals(0, (show.start.toEpochMilli() - EPOCH) % 364_000, "blok počinje sa petljom videa");
        assertEquals(EpgGenerator.showBlockMs(364_000), block);
        assertEquals("MasterChef", ev.get(1).title);
        assertEquals(show.end, ev.get(1).start);
        assertEquals(3_600_000, ev.get(1).end.toEpochMilli() - ev.get(1).start.toEpochMilli());
        assertEquals("Priče iz kulinarske bašte", ev.get(2).title);
        assertEquals(ev.get(1).end, ev.get(2).start);
        assertEquals(3, ev.stream().map(x -> x.id).distinct().count(), "jedinstveni id-jevi");

        // Posle kraja bloka video emisija je ponovo tekuća, a dodatne emisije se pomeraju iza nje.
        Instant later = show.end.plusSeconds(1);
        List<EpgGenerator.Event> ev2 = EpgGenerator.scheduleEvents(c, 364_000, EPOCH, e.showsOf("ch1"),
                later.minusSeconds(3600), later.plusSeconds(24 * 3600), later);
        assertEquals("Baklava", ev2.get(0).title);
        assertEquals(show.end, ev2.get(0).start);
    }

    @Test
    void epgServesExtraShowsWithEncodedImageUrls(@TempDir Path epg) throws Exception {
        EpgCatalog e = epgCatalog(epg);
        RestServer r = new RestServer(e.rename(catalog), 0, "rtsp://10.0.2.2:8554", EPOCH, e);
        r.start();
        try {
            String base = "http://127.0.0.1:" + r.port();
            HttpURLConnection c = (HttpURLConnection) new URL(base + "/api/epg?serviceId=ch1").openConnection();
            assertEquals(200, c.getResponseCode());
            String body = new String(c.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(body.contains("\"title\":\"Baklava\""), body);
            assertTrue(body.contains("\"title\":\"MasterChef\""), body);
            assertTrue(body.contains("\"image\":\"" + base + "/images/Master%20Chef.jpg\""), body);

            HttpURLConnection img = (HttpURLConnection) new URL(base + "/images/Master%20Chef.jpg").openConnection();
            assertEquals(200, img.getResponseCode());
            assertArrayEquals(JPEG, img.getInputStream().readAllBytes());
            assertEquals(404, ((HttpURLConnection) new URL(base + "/images/nema.jpg").openConnection()).getResponseCode());
            assertEquals(404, ((HttpURLConnection) new URL(base + "/images/..%2F" + EpgCatalog.FILE_NAME).openConnection()).getResponseCode());

            HttpURLConnection svc = (HttpURLConnection) new URL(base + "/api/services/ch1").openConnection();
            assertTrue(new String(svc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).contains("\"name\":\"24Kitchen\""));
        } finally {
            r.stop();
        }
    }

    @Test
    void currentShowFollowsTheClientClock() throws Exception {
        // Klijent čiji sat kasni ~6 h (kao emulator): traži od (svoje sada − 1 h) i dobija video emisiju kao tekuću.
        Instant clientNow = Instant.now().minusSeconds(6 * 3600 + 480);
        String q = "/api/epg?serviceId=ch1&from=" + clientNow.minusSeconds(3600) + "&to=" + clientNow.plusSeconds(24 * 3600);
        HttpURLConnection c = open(q);
        assertEquals(200, c.getResponseCode());
        String body = new String(c.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int s0 = body.indexOf("\"start\":\"") + 9, e0 = body.indexOf("\"end\":\"") + 7;
        Instant start = Instant.parse(body.substring(s0, body.indexOf('"', s0)));
        Instant end = Instant.parse(body.substring(e0, body.indexOf('"', e0)));
        assertTrue(body.indexOf("\"title\":\"Baklava\"") < body.indexOf("\"start\""), body);
        assertTrue(!start.isAfter(clientNow) && end.isAfter(clientNow), "tekuća po satu klijenta: " + body);
    }
}
