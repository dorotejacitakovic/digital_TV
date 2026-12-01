package m11.server.media;

import m11.server.common.Args;
import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.Quality;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * Provera generisanih medija (TR-013, O06): SPTS, program_number iz kataloga, isti PID-ovi u sva tri kvaliteta,
 * GOP od 1 s i vremenska usklađenost ključnih kadrova LOW/MEDIUM/HIGH. Ako je dostupan ffprobe, njegov
 * nezavisni izveštaj se dodaje u media/manifest.txt zajedno sa SHA-256 kontrolnim sumama.
 */
public final class MediaVerifier {
    private MediaVerifier() {}

    public static void main(String[] argv) throws Exception {
        Args a = new Args(argv);
        Path media = Paths.get(a.get("media", "media")).toAbsolutePath();
        List<String> errors = verify(media, a.get("ffprobe", "ffprobe"), true);
        if (!errors.isEmpty()) {
            System.out.println("[M11] PROVERA MEDIJA: NEUSPEŠNO");
            errors.forEach(e -> System.out.println("  - " + e));
            System.exit(1);
        }
        System.out.println("[M11] PROVERA MEDIJA: USPEŠNO – izveštaj u " + media.resolve("manifest.txt"));
    }

    public static List<String> verify(Path media, String ffprobe, boolean writeManifest) throws Exception {
        ChannelCatalog cat = ChannelCatalog.load(media);
        List<String> errors = new ArrayList<>();
        StringBuilder m = new StringBuilder();
        StringBuilder sums = new StringBuilder(); // format sha256sum / install.ps1: "<hash> *<fajl>"
        m.append("# M11 manifest test medija\n");
        boolean fromVideos = cat.channels().stream().anyMatch(c -> c.showTitle != null);
        m.append(fromVideos
                ? "# Poreklo: stvarni video snimci (tools/emisije.properties), prekodirani FFmpeg-om; nije snimak stvarnog multipleksa.\n"
                : "# Poreklo: sintetički uzorak (FFmpeg lavfi testsrc2 + sine), nije snimak stvarnog multipleksa.\n");
        m.append("# Trajanje petlje: ").append(fromVideos ? "po kanalu (vidi ispod)" : cat.durationSec + " s")
                .append(", ").append(cat.fps).append(" fps\n\n");
        for (Channel c : cat.channels()) {
            TsFileIndex ref = null;
            for (Quality q : Quality.values()) {
                Path f = cat.fileFor(c, q);
                m.append("## ").append(c.id).append(' ').append(q).append(" – ").append(f.getFileName()).append('\n');
                if (c.showTitle != null) {
                    m.append("emisija=").append(c.showTitle).append(" petlja=").append(cat.durationSecOf(c)).append(" s\n");
                }
                if (!Files.exists(f)) {
                    errors.add(f + " ne postoji");
                    continue;
                }
                TsFileIndex idx = TsFileIndex.build(f);
                String hash = sha256(f);
                sums.append(hash).append(" *").append(f.getFileName()).append('\n');
                m.append("size=").append(Files.size(f)).append(" sha256=").append(hash).append('\n');
                m.append(String.format("program_number=%d pmt_pid=0x%X pcr_pid=0x%X video_pid=0x%X (stream_type 0x%02X) "
                                + "audio_pid=0x%X (stream_type 0x%02X) keyframes=%d pcr=%d first_video_pts=%d%n",
                        idx.programNumber, idx.pmtPid, idx.pcrPid, idx.videoPid, idx.videoStreamType,
                        idx.audioPid, idx.audioStreamType, idx.keyframeCount(), idx.pcrCount(), idx.firstVideoPts));
                if (idx.programNumber != c.programNumber) {
                    errors.add(f.getFileName() + ": program_number " + idx.programNumber + " ≠ katalog " + c.programNumber);
                }
                if (idx.videoStreamType != 0x1B) errors.add(f.getFileName() + ": video nije H.264 (0x1B)");
                if (idx.audioStreamType != 0x0F) errors.add(f.getFileName() + ": audio nije AAC ADTS (0x0F)");
                int expectedKeys = cat.durationSecOf(c); // GOP 1 s
                if (Math.abs(idx.keyframeCount() - expectedKeys) > 1) {
                    errors.add(f.getFileName() + ": broj ključnih kadrova " + idx.keyframeCount() + ", očekivano ~" + expectedKeys);
                }
                if (ref == null) {
                    ref = idx;
                } else {
                    if (idx.videoPid != ref.videoPid || idx.audioPid != ref.audioPid || idx.pmtPid != ref.pmtPid) {
                        errors.add(c.id + " " + q + ": PID-ovi se razlikuju od LOW kvaliteta");
                    }
                    int n = Math.min(idx.keyframeCount(), ref.keyframeCount());
                    for (int i = 0; i < n; i++) {
                        if (idx.keyframePts(i) != ref.keyframePts(i)) {
                            errors.add(c.id + " " + q + ": ključni kadar " + i + " nije vremenski usklađen sa LOW ("
                                    + idx.keyframePts(i) + " ≠ " + ref.keyframePts(i) + ")");
                            break;
                        }
                    }
                }
                String probe = ffprobe(ffprobe, f);
                if (probe != null) m.append("ffprobe:\n").append(probe).append('\n');
                m.append('\n');
            }
            if (c.image != null && !Files.exists(media.resolve(c.image))) errors.add(c.id + ": nema slike " + c.image);
        }
        if (writeManifest) {
            Files.writeString(media.resolve("manifest.txt"), m.toString(), StandardCharsets.UTF_8);
            Files.writeString(media.resolve("SHA256SUMS.txt"), sums.toString(), StandardCharsets.UTF_8);
        }
        return errors;
    }

    static String ffprobe(String ffprobe, Path f) {
        try {
            Process p = new ProcessBuilder(ffprobe, "-v", "error",
                    "-show_entries", "program=program_id,program_num,pmt_pid,pcr_pid:stream=index,id,codec_name,"
                            + "codec_type,width,height,r_frame_rate,sample_rate,channels,bit_rate",
                    "-of", "compact", f.toString()).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            p.waitFor();
            return out.trim();
        } catch (IOException | InterruptedException e) {
            return null;
        }
    }

    static String sha256(Path f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
