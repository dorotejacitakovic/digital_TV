package m11.core;

import m11.core.model.EpgEvent;
import m11.core.platform.Diag;
import m11.core.platform.Http;
import m11.core.service.RestClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** REST Client čita sliku emisije (polje "image"); emisija bez slike ima imageUrl == null. */
class EpgImageTest {
    @Test
    void imageUrlIsParsedAndOptional() throws Exception {
        String body = "[{\"id\":\"ch1-1\",\"serviceId\":\"ch1\",\"title\":\"Baklava\",\"start\":\"2026-12-01T10:00:00Z\","
                + "\"end\":\"2026-12-01T10:06:04Z\",\"description\":\"Recept\",\"image\":\"http://10.0.2.2:8080/images/ch1.jpg\"},"
                + "{\"id\":\"ch2-1\",\"serviceId\":\"ch2\",\"title\":\"Dnevnik\",\"start\":\"2026-12-01T10:00:00Z\","
                + "\"end\":\"2026-12-01T10:30:00Z\"}]";
        Http http = (url, timeoutMs) -> new Http.Response(200, body);
        List<EpgEvent> ev = new RestClient("http://10.0.2.2:8080", http, 1000, Diag.NONE).fetchEpg(0, 1);
        assertEquals(2, ev.size());
        assertEquals("http://10.0.2.2:8080/images/ch1.jpg", ev.get(0).imageUrl);
        assertEquals(364_000, ev.get(0).endUtcMs - ev.get(0).startUtcMs);
        assertNull(ev.get(1).imageUrl);
        assertNull(ev.get(1).description);
    }
}
