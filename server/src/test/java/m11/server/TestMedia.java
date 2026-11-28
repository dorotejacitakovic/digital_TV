package m11.server;

import m11.server.common.ChannelCatalog;
import m11.server.common.Log;
import m11.server.media.MediaGenerator;
import org.junit.jupiter.api.Assumptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Kratki test mediji (8 s, 1 kanal) generisani FFmpeg-om jednom po pokretanju testova. */
final class TestMedia {
    static final int DURATION = 20; // dovoljno dugo da audio PES-ovi imaju različita trajanja (regresija zvuka)
    private static ChannelCatalog catalog;

    private TestMedia() {}

    static synchronized ChannelCatalog get() throws Exception {
        if (catalog != null) return catalog;
        Log.setQuiet(true);
        Path dir = Paths.get(System.getProperty("m11.testMedia", "build/test-media"));
        String ffmpeg = System.getProperty("m11.ffmpeg", "ffmpeg");
        if (Files.exists(dir.resolve(ChannelCatalog.FILE_NAME))) {
            ChannelCatalog c = ChannelCatalog.load(dir);
            if (c.durationSec == DURATION) return catalog = c;
        }
        try {
            new ProcessBuilder(ffmpeg, "-version").start().waitFor();
        } catch (Exception e) {
            Assumptions.abort("FFmpeg nije dostupan – integracioni test preskočen");
        }
        catalog = MediaGenerator.generate(dir, DURATION, 1, ffmpeg, null, false);
        return catalog;
    }
}
