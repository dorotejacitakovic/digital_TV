package m11.server.common;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Katalog kanala koji generator medija upisuje u media/channels.properties,
 * a oba servera čitaju. Jedan izvor istine za identitet servisa (ASM-007, R11).
 */
public final class ChannelCatalog {
    public static final String FILE_NAME = "channels.properties";

    public final Path mediaDir;
    public final int durationSec;
    public final int fps;
    private final List<Channel> channels;

    public ChannelCatalog(Path mediaDir, int durationSec, int fps, List<Channel> channels) {
        this.mediaDir = mediaDir;
        this.durationSec = durationSec;
        this.fps = fps;
        List<Channel> sorted = new ArrayList<>(channels);
        sorted.sort(Comparator.comparingInt(c -> c.number));
        this.channels = Collections.unmodifiableList(sorted);
    }

    public List<Channel> channels() {
        return channels;
    }

    public Channel byId(String id) {
        for (Channel c : channels) if (c.id.equals(id)) return c;
        return null;
    }

    public Path fileFor(Channel c, Quality q) {
        return mediaDir.resolve(c.file(q));
    }

    /** Trajanje petlje kanala u sekundama (sopstveno trajanje videa ili zajedničko iz kataloga). */
    public int durationSecOf(Channel c) {
        return c.durationSec > 0 ? c.durationSec : durationSec;
    }

    public static ChannelCatalog load(Path mediaDir) throws IOException {
        Path f = mediaDir.resolve(FILE_NAME);
        if (!Files.exists(f)) {
            throw new IOException("Nema kataloga " + f + " – prvo pokrenite generisanje medija (tools/generate-media).");
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        int duration = Integer.parseInt(p.getProperty("media.durationSec").trim());
        int fps = Integer.parseInt(p.getProperty("media.fps", "25").trim());
        List<Channel> list = new ArrayList<>();
        for (String id : p.getProperty("channels").split(",")) {
            id = id.trim();
            if (id.isEmpty()) continue;
            Map<Quality, String> files = new EnumMap<>(Quality.class);
            for (Quality q : Quality.values()) {
                String file = p.getProperty(id + "." + q.name());
                if (file == null) throw new IOException("Kanal " + id + " nema fajl za " + q);
                files.put(q, file.trim());
            }
            String dur = p.getProperty(id + ".durationSec");
            list.add(new Channel(id,
                    Integer.parseInt(p.getProperty(id + ".number").trim()),
                    p.getProperty(id + ".name").trim(),
                    Integer.parseInt(p.getProperty(id + ".programNumber").trim()),
                    files,
                    dur == null ? 0 : Integer.parseInt(dur.trim()),
                    trimmed(p.getProperty(id + ".title")),
                    trimmed(p.getProperty(id + ".description")),
                    trimmed(p.getProperty(id + ".image"))));
        }
        return new ChannelCatalog(mediaDir, duration, fps, list);
    }

    public void save() throws IOException {
        StringBuilder ids = new StringBuilder();
        Properties p = new Properties();
        p.setProperty("media.durationSec", Integer.toString(durationSec));
        p.setProperty("media.fps", Integer.toString(fps));
        for (Channel c : channels) {
            if (ids.length() > 0) ids.append(',');
            ids.append(c.id);
            p.setProperty(c.id + ".number", Integer.toString(c.number));
            p.setProperty(c.id + ".name", c.name);
            p.setProperty(c.id + ".programNumber", Integer.toString(c.programNumber));
            for (Quality q : Quality.values()) p.setProperty(c.id + "." + q.name(), c.file(q));
            if (c.durationSec > 0) p.setProperty(c.id + ".durationSec", Integer.toString(c.durationSec));
            if (c.showTitle != null) p.setProperty(c.id + ".title", c.showTitle);
            if (c.showDescription != null) p.setProperty(c.id + ".description", c.showDescription);
            if (c.image != null) p.setProperty(c.id + ".image", c.image);
        }
        p.setProperty("channels", ids.toString());
        Files.createDirectories(mediaDir);
        try (Writer w = Files.newBufferedWriter(mediaDir.resolve(FILE_NAME), StandardCharsets.UTF_8)) {
            p.store(w, "M11 katalog kanala – generisano alatom MediaGenerator");
        }
    }

    private static String trimmed(String s) {
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }
}
