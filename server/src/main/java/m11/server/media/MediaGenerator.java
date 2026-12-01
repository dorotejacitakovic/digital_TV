package m11.server.media;

import m11.server.common.Args;
import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.Quality;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Generiše sintetičke test medije pomoću FFmpeg-a (odgovori na pitanja, tačka 9; O06/O14):
 * 3 kanala × LOW/MEDIUM/HIGH, H.264 + AAC, GOP 1 s, SPTS sa program_number 101/102/103,
 * isti PID-ovi za sva tri kvaliteta (video 0x100, audio 0x101, PMT 0x1000).
 * U kadru: naziv kanala, kvalitet i vreme programa; audio je ton različite frekvencije po kanalu.
 *
 * Upotreba: MediaGenerator --out media [--duration 600] [--channels 3] [--ffmpeg ffmpeg] [--font putanja]
 *
 * <p>Kanali iz stvarnih videa: MediaGenerator --out media --videos folder --shows tools/emisije.properties
 * [--ffmpeg ffmpeg] [--ffprobe ffprobe]. Svaki video postaje jedan kanal (petlja dužine videa) i jedna emisija
 * u EPG-u; slika emisije se prebacuje u media/ kao JPEG 640×360.
 */
public final class MediaGenerator {
    public static final int FPS = 25;
    public static final int VIDEO_PID = 0x100;
    public static final int AUDIO_PID = 0x101;
    public static final int PMT_PID = 0x1000;

    /** id, broj, naziv, program_number, boja trake, frekvencija tona. */
    static final Object[][] CHANNELS = {
            {"ch1", 1, "M11 Vesti", 101, "0x1E4FD8", 440},
            {"ch2", 2, "M11 Sport", 102, "0x1E9E3C", 660},
            {"ch3", 3, "M11 Film", 103, "0xC0392B", 880},
    };

    private MediaGenerator() {}

    public static void main(String[] argv) throws Exception {
        Args a = new Args(argv);
        Path out = Paths.get(a.get("out", "media")).toAbsolutePath();
        int duration = a.getInt("duration", 600);
        int count = Math.min(a.getInt("channels", 3), CHANNELS.length);
        String ffmpeg = a.get("ffmpeg", "ffmpeg");
        String font = a.get("font", null);
        if (a.has("videos")) {
            String ffprobe = a.get("ffprobe", siblingTool(ffmpeg, "ffprobe"));
            generateFromVideos(out, Paths.get(a.get("videos", ".")), Paths.get(a.get("shows", "tools/emisije.properties")),
                    ffmpeg, ffprobe, true);
            MediaVerifier.main(new String[]{"--media", out.toString(), "--ffprobe", ffprobe});
            return;
        }
        generate(out, duration, count, ffmpeg, font, true);
        MediaVerifier.main(new String[]{"--media", out.toString()});
    }

    public static ChannelCatalog generate(Path out, int duration, int count, String ffmpeg, String font, boolean verbose)
            throws IOException, InterruptedException {
        Files.createDirectories(out.resolve("logs"));
        String fontFile = font != null ? font : findFont();
        if (fontFile == null) {
            throw new IOException("Nije pronađen font za drawtext; navedite ga sa --font (npr. C:/Windows/Fonts/arial.ttf)");
        }
        List<Channel> channels = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Object[] c = CHANNELS[i];
            String id = (String) c[0];
            Map<Quality, String> files = new EnumMap<>(Quality.class);
            for (Quality q : Quality.values()) {
                String name = id + "_" + q.pathSegment() + ".ts";
                files.put(q, name);
                if (verbose) System.out.println("[M11] Generišem " + name + " (" + q.width + "x" + q.height + ", "
                        + q.videoBitrate / 1000 + " kb/s, " + duration + " s) ...");
                List<String> cmd = command(ffmpeg, fontFile, (String) c[2], (Integer) c[3], (String) c[4],
                        (Integer) c[5], q, duration, out.resolve(name));
                Process p = new ProcessBuilder(cmd)
                        .redirectErrorStream(true)
                        .redirectOutput(out.resolve("logs").resolve("ffmpeg_" + id + "_" + q.pathSegment() + ".log").toFile())
                        .start();
                int rc = p.waitFor();
                if (rc != 0) {
                    throw new IOException("FFmpeg nije uspeo (" + rc + ") za " + name + "; pogledajte media/logs/");
                }
            }
            channels.add(new Channel(id, (Integer) c[1], (String) c[2], (Integer) c[3], files));
        }
        ChannelCatalog catalog = new ChannelCatalog(out, duration, FPS, channels);
        catalog.save();
        if (verbose) System.out.println("[M11] Katalog upisan: " + out.resolve(ChannelCatalog.FILE_NAME));
        return catalog;
    }

    static List<String> command(String ffmpeg, String fontFile, String name, int programNumber, String color,
                                int toneHz, Quality q, int duration, Path outFile) {
        String font = escapeFilterPath(fontFile);
        String label = name + "  |  " + q.name() + "  " + q.width + "x" + q.height;
        String vf = "drawbox=x=0:y=0:w=iw:h=ih/6:color=" + color + "@0.85:t=fill"
                + ",drawtext=fontfile='" + font + "':text='" + label + "':fontsize=h/16:fontcolor=white:x=w/30:y=h/24"
                + ",drawtext=fontfile='" + font + "':text='%{pts\\:hms}':fontsize=h/9:fontcolor=yellow"
                + ":box=1:boxcolor=black@0.6:boxborderw=12:x=(w-tw)/2:y=h-th-h/10";
        int vb = q.videoBitrate;
        List<String> cmd = new ArrayList<>(List.of(
                ffmpeg, "-hide_banner", "-nostdin", "-y",
                "-f", "lavfi", "-i", "testsrc2=size=" + q.width + "x" + q.height + ":rate=" + FPS,
                "-f", "lavfi", "-i", "sine=frequency=" + toneHz + ":sample_rate=48000:beep_factor=4",
                "-t", Integer.toString(duration),
                "-map", "0:v", "-map", "1:a",
                "-vf", vf,
                "-c:v", "libx264", "-preset", "veryfast", "-profile:v", "main", "-pix_fmt", "yuv420p",
                "-bf", "0", "-g", Integer.toString(FPS), "-keyint_min", Integer.toString(FPS), "-sc_threshold", "0",
                "-force_key_frames", "expr:gte(t,n_forced*1)",
                "-b:v", Integer.toString(vb), "-maxrate", Integer.toString(vb), "-bufsize", Integer.toString(vb),
                "-c:a", "aac", "-b:a", "128k", "-ac", "2", "-ar", "48000",
                "-f", "mpegts",
                "-mpegts_service_id", Integer.toString(programNumber),
                "-mpegts_pmt_start_pid", Integer.toString(PMT_PID),
                "-streamid", "0:" + VIDEO_PID, "-streamid", "1:" + AUDIO_PID,
                "-metadata", "service_name=" + name, "-metadata", "service_provider=M11",
                "-pat_period", "0.1", "-pcr_period", "20",
                outFile.toString()));
        return cmd;
    }

    // ------------------------------------------------------------------ kanali iz stvarnih videa

    /**
     * Pravi po jedan kanal za svaki video iz opisa emisija: LOW/MEDIUM/HIGH sa istim parametrima kao sintetički
     * mediji (H.264 + AAC, 25 fps, GOP 1 s, isti PID-ovi), trajanje petlje = ceo broj sekundi videa.
     */
    public static ChannelCatalog generateFromVideos(Path out, Path videoDir, Path showsFile, String ffmpeg,
                                                    String ffprobe, boolean verbose)
            throws IOException, InterruptedException {
        Properties shows = new Properties();
        try (Reader r = Files.newBufferedReader(showsFile, StandardCharsets.UTF_8)) {
            shows.load(r);
        }
        Files.createDirectories(out.resolve("logs"));
        deleteOldMedia(out);
        List<Channel> channels = new ArrayList<>();
        int number = 0, maxDuration = 0;
        for (String id : shows.getProperty("channels", "").split(",")) {
            id = id.trim();
            if (id.isEmpty()) continue;
            number++;
            Path video = videoDir.resolve(required(shows, id + ".video"));
            if (!Files.exists(video)) throw new IOException("Nema videa " + video);
            int duration = (int) Math.floor(probeDuration(ffprobe, video));
            if (duration < 2) throw new IOException("Video je prekratak: " + video);
            maxDuration = Math.max(maxDuration, duration);
            String name = required(shows, id + ".name");
            int programNumber = 100 + number;
            Map<Quality, String> files = new EnumMap<>(Quality.class);
            for (Quality q : Quality.values()) {
                String file = id + "_" + q.pathSegment() + ".ts";
                files.put(q, file);
                if (verbose) System.out.println("[M11] " + name + ": " + file + " (" + q.width + "x" + q.height + ", "
                        + q.videoBitrate / 1000 + " kb/s, " + duration + " s) iz " + video.getFileName() + " ...");
                run(videoCommand(ffmpeg, video, name, programNumber, q, duration, out.resolve(file)),
                        out.resolve("logs").resolve("ffmpeg_" + id + "_" + q.pathSegment() + ".log"), file);
            }
            String image = null;
            String imageSrc = shows.getProperty(id + ".image");
            if (imageSrc != null && !imageSrc.isBlank()) {
                Path src = videoDir.resolve(imageSrc.trim());
                if (!Files.exists(src)) throw new IOException("Nema slike " + src);
                image = id + ".jpg";
                if (verbose) System.out.println("[M11] " + name + ": slika " + image + " iz " + src.getFileName());
                run(imageCommand(ffmpeg, src, out.resolve(image)),
                        out.resolve("logs").resolve("ffmpeg_" + id + "_image.log"), image);
            }
            channels.add(new Channel(id, number, name, programNumber, files, duration,
                    required(shows, id + ".title"), shows.getProperty(id + ".description"), image));
        }
        if (channels.isEmpty()) throw new IOException(showsFile + ": nije naveden nijedan kanal (channels=...)");
        ChannelCatalog catalog = new ChannelCatalog(out, maxDuration, FPS, channels);
        catalog.save();
        if (verbose) System.out.println("[M11] Katalog upisan: " + out.resolve(ChannelCatalog.FILE_NAME));
        return catalog;
    }

    static List<String> videoCommand(String ffmpeg, Path video, String name, int programNumber, Quality q,
                                     int duration, Path outFile) {
        // Slika se skalira uz očuvan odnos stranica (crne trake po potrebi); tpad/apad garantuju da video i ton
        // traju tačno `duration` sekundi, pa se petlja na serveru ne pomera.
        String vf = "fps=" + FPS
                + ",scale=" + q.width + ":" + q.height + ":force_original_aspect_ratio=decrease"
                + ",pad=" + q.width + ":" + q.height + ":(ow-iw)/2:(oh-ih)/2:color=black,setsar=1"
                + ",tpad=stop_mode=clone:stop_duration=2";
        int vb = q.videoBitrate;
        return new ArrayList<>(List.of(
                ffmpeg, "-hide_banner", "-nostdin", "-y",
                "-i", video.toString(),
                "-t", Integer.toString(duration),
                "-map", "0:v:0", "-map", "0:a:0",
                "-vf", vf,
                "-af", "aresample=48000,apad",
                "-c:v", "libx264", "-preset", "veryfast", "-profile:v", "main", "-pix_fmt", "yuv420p",
                "-bf", "0", "-g", Integer.toString(FPS), "-keyint_min", Integer.toString(FPS), "-sc_threshold", "0",
                "-force_key_frames", "expr:gte(t,n_forced*1)",
                "-b:v", Integer.toString(vb), "-maxrate", Integer.toString(vb), "-bufsize", Integer.toString(vb),
                "-c:a", "aac", "-b:a", "128k", "-ac", "2", "-ar", "48000",
                "-f", "mpegts",
                "-mpegts_service_id", Integer.toString(programNumber),
                "-mpegts_pmt_start_pid", Integer.toString(PMT_PID),
                "-streamid", "0:" + VIDEO_PID, "-streamid", "1:" + AUDIO_PID,
                "-metadata", "service_name=" + name, "-metadata", "service_provider=M11",
                "-pat_period", "0.1", "-pcr_period", "20",
                outFile.toString()));
    }

    /** Slika emisije za EPG: JPEG 640×360 (isečena na 16:9), mala za prenos do klijenta. */
    static List<String> imageCommand(String ffmpeg, Path src, Path outFile) {
        return new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-nostdin", "-y", "-i", src.toString(),
                "-vf", "scale=640:360:force_original_aspect_ratio=increase,crop=640:360,setsar=1",
                "-frames:v", "1", "-q:v", "3", outFile.toString()));
    }

    private static void run(List<String> cmd, Path log, String what) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        int rc = p.waitFor();
        if (rc != 0) throw new IOException("FFmpeg nije uspeo (" + rc + ") za " + what + "; pogledajte " + log);
    }

    /** Trajanje videa u sekundama (ffprobe, format=duration). */
    static double probeDuration(String ffprobe, Path video) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(ffprobe, "-v", "error", "-show_entries", "format=duration",
                "-of", "default=noprint_wrappers=1:nokey=1", video.toString()).redirectErrorStream(true).start();
        String text = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        if (p.waitFor() != 0) throw new IOException("ffprobe nije uspeo za " + video + ": " + text);
        try {
            return Double.parseDouble(text.lines().findFirst().orElse("").trim());
        } catch (NumberFormatException e) {
            throw new IOException("ffprobe nije vratio trajanje za " + video + ": " + text);
        }
    }

    /** Brišu se TS fajlovi i slike prethodnog generisanja, da u media/ ne ostanu kanali kojih više nema. */
    private static void deleteOldMedia(Path out) throws IOException {
        try (java.util.stream.Stream<Path> files = Files.list(out)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String n = f.getFileName().toString();
                if (n.matches("ch\\d+(_(low|medium|high)\\.ts|\\.jpg)")) Files.delete(f);
            }
        }
    }

    private static String required(Properties p, String key) throws IOException {
        String v = p.getProperty(key);
        if (v == null || v.isBlank()) throw new IOException("Opis emisija: nedostaje " + key);
        return v.trim();
    }

    /** ffprobe pored ffmpeg-a (npr. C:/ffmpeg/bin/ffmpeg.exe → C:/ffmpeg/bin/ffprobe.exe). */
    static String siblingTool(String ffmpeg, String tool) {
        Path p = Paths.get(ffmpeg);
        String n = p.getFileName().toString();
        if (!n.toLowerCase(java.util.Locale.ROOT).startsWith("ffmpeg")) return tool;
        String sibling = tool + n.substring("ffmpeg".length());
        return p.getParent() == null ? sibling : p.getParent().resolve(sibling).toString();
    }


    /** U FFmpeg filtrima ':' i '\' moraju biti zaštićeni (Windows: C\:/Windows/Fonts/arial.ttf). */
    static String escapeFilterPath(String path) {
        return path.replace('\\', '/').replace(":", "\\:");
    }

    static String findFont() {
        String[] candidates = {
                "C:/Windows/Fonts/arialbd.ttf", "C:/Windows/Fonts/arial.ttf", "C:/Windows/Fonts/segoeui.ttf",
                "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                "/usr/share/fonts/truetype/freefont/FreeSansBold.ttf",
                "/System/Library/Fonts/Supplemental/Arial Bold.ttf", "/Library/Fonts/Arial.ttf",
        };
        for (String c : candidates) if (Files.exists(Paths.get(c))) return c;
        return null;
    }
}
