package m11.server.media;

import m11.server.common.Args;
import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.Quality;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Generiše sintetičke test medije pomoću FFmpeg-a (odgovori na pitanja, tačka 9; O06/O14):
 * 3 kanala × LOW/MEDIUM/HIGH, H.264 + AAC, GOP 1 s, SPTS sa program_number 101/102/103,
 * isti PID-ovi za sva tri kvaliteta (video 0x100, audio 0x101, PMT 0x1000).
 * U kadru: naziv kanala, kvalitet i vreme programa; audio je ton različite frekvencije po kanalu.
 *
 * Upotreba: MediaGenerator --out media [--duration 600] [--channels 3] [--ffmpeg ffmpeg] [--font putanja]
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
