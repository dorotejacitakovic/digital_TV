package m11.server.common;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * EPG katalog (folder epg/): nazivi kanala i dodatne emisije koje se u programskom vodiču prikazuju posle emisije
 * koju kanal zaista emituje. Kanal i dalje emituje samo svoj video – dodatne emisije postoje samo u EPG-u.
 *
 * <pre>
 * epg/emisije.properties   chN.name, chN.M.title / minutes / description / image   (M = 2, 3, ...)
 * epg/slike/               slike dodatnih emisija (JPEG)
 * </pre>
 */
public final class EpgCatalog {
    public static final String FILE_NAME = "emisije.properties";
    public static final String IMAGE_DIR = "slike";

    /** Dodatna emisija kanala. */
    public static final class Show {
        public final String title;
        public final int minutes;
        public final String description;
        /** Naziv fajla u epg/slike ili null. */
        public final String image;

        public Show(String title, int minutes, String description, String image) {
            this.title = title;
            this.minutes = minutes;
            this.description = description;
            this.image = image;
        }
    }

    public final Path imageDir;
    private final Map<String, String> names;
    private final Map<String, List<Show>> shows;

    public EpgCatalog(Path imageDir, Map<String, String> names, Map<String, List<Show>> shows) {
        this.imageDir = imageDir;
        this.names = Collections.unmodifiableMap(new HashMap<>(names));
        Map<String, List<Show>> m = new HashMap<>();
        for (Map.Entry<String, List<Show>> e : shows.entrySet()) m.put(e.getKey(), List.copyOf(e.getValue()));
        this.shows = Collections.unmodifiableMap(m);
    }

    /** Prazan katalog: nema dodatnih emisija ni promene naziva. */
    public static EpgCatalog empty() {
        return new EpgCatalog(null, Map.of(), Map.of());
    }

    /** Dodatne emisije kanala, redom (prazna lista ako ih nema). */
    public List<Show> showsOf(String channelId) {
        return shows.getOrDefault(channelId, List.of());
    }

    /** Naziv kanala iz EPG kataloga ili null. */
    public String nameOf(String channelId) {
        return names.get(channelId);
    }

    /** Da li je naziv slika neke dodatne emisije (služe se samo slike iz kataloga). */
    public boolean hasImage(String name) {
        if (imageDir == null || name == null) return false;
        for (List<Show> l : shows.values()) for (Show s : l) if (name.equals(s.image)) return true;
        return false;
    }

    /** Katalog kanala sa nazivima iz EPG kataloga (kanali bez naziva u EPG katalogu ostaju isti). */
    public ChannelCatalog rename(ChannelCatalog catalog) {
        if (names.isEmpty()) return catalog;
        List<Channel> list = new ArrayList<>();
        for (Channel c : catalog.channels()) {
            String n = names.get(c.id);
            list.add(n == null ? c : c.withName(n));
        }
        return new ChannelCatalog(catalog.mediaDir, catalog.durationSec, catalog.fps, list);
    }

    /** Učitava epg/emisije.properties; ako folder ili fajl ne postoje, vraća prazan katalog. */
    public static EpgCatalog load(Path epgDir) throws IOException {
        Path f = epgDir.resolve(FILE_NAME);
        if (!Files.exists(f)) return empty();
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        Path images = epgDir.resolve(IMAGE_DIR);
        Map<String, String> names = new HashMap<>();
        Map<String, List<Show>> shows = new HashMap<>();
        for (String key : p.stringPropertyNames()) {
            int dot = key.indexOf('.');
            if (dot <= 0) continue;
            String id = key.substring(0, dot);
            if (key.equals(id + ".name")) {
                String n = trimmed(p.getProperty(key));
                if (n != null) names.put(id, n);
            } else if (!shows.containsKey(id)) {
                shows.put(id, showsOf(p, id, images));
            }
        }
        shows.values().removeIf(List::isEmpty);
        return new EpgCatalog(images, names, shows);
    }

    private static List<Show> showsOf(Properties p, String id, Path images) throws IOException {
        List<Show> out = new ArrayList<>();
        // Emisija 1 je video kanala; dodatne emisije su 2, 3, ... bez preskakanja.
        for (int m = 2; ; m++) {
            String prefix = id + "." + m + ".";
            String title = trimmed(p.getProperty(prefix + "title"));
            if (title == null) break;
            String min = trimmed(p.getProperty(prefix + "minutes"));
            int minutes;
            try {
                minutes = min == null ? 30 : Integer.parseInt(min);
            } catch (NumberFormatException e) {
                throw new IOException("EPG katalog: neispravno trajanje " + prefix + "minutes=" + min);
            }
            if (minutes <= 0) throw new IOException("EPG katalog: trajanje mora biti pozitivno (" + prefix + "minutes)");
            String image = trimmed(p.getProperty(prefix + "image"));
            if (image != null && (image.contains("/") || image.contains("\\") || image.contains(".."))) {
                throw new IOException("EPG katalog: slika mora biti samo naziv fajla (" + prefix + "image)");
            }
            if (image != null && !Files.isRegularFile(images.resolve(image))) {
                System.err.println("[M11] EPG katalog: nema slike " + images.resolve(image) + " – emisija „" + title
                        + "“ biće bez slike");
                image = null;
            }
            out.add(new Show(title, minutes, trimmed(p.getProperty(prefix + "description")), image));
        }
        return out;
    }

    private static String trimmed(String s) {
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }
}
