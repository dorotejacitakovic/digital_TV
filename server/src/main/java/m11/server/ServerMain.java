package m11.server;

import m11.server.common.Args;
import m11.server.common.Channel;
import m11.server.common.ChannelCatalog;
import m11.server.common.EpgCatalog;
import m11.server.common.Log;
import m11.server.rest.EpgGenerator;
import m11.server.rest.RestServer;
import m11.server.rtsp.AdminServer;
import m11.server.rtsp.LiveClock;
import m11.server.rtsp.RtspServer;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Pokretanje simulacionih servera. Uloge su logički odvojene (D07) i mogu se pokrenuti zasebno:
 * <pre>
 *   --role all|rest|rtsp   (podrazumevano all)
 *   --media media          folder sa channels.properties i TS fajlovima
 *   --epg epg              EPG katalog: nazivi kanala i dodatne emisije u vodiču (podrazumevano: epg/ pored media/)
 *   --public-host 10.0.2.2 adresa host računara kako je vidi Android emulator (za lokatore u REST odgovoru)
 *   --rest-port 8080 --rtsp-port 8554 --admin-port 8555
 *   --epoch-ms N           početak simuliranog programa (podrazumevano: ponoć pre dva dana, Europe/Belgrade –
 *                          isto sidro kao EPG, pa emisija u vodiču počinje tačno kad i video na kanalu)
 * </pre>
 */
public final class ServerMain {
    private ServerMain() {}

    public static void main(String[] argv) throws Exception {
        Args a = new Args(argv);
        Path media = Paths.get(a.get("media", "media")).toAbsolutePath();
        String role = a.get("role", "all");
        String host = a.get("public-host", "10.0.2.2");
        int restPort = a.getInt("rest-port", 8080);
        int rtspPort = a.getInt("rtsp-port", 8554);
        int adminPort = a.getInt("admin-port", 8555);
        Path epgDir = a.has("epg") ? Paths.get(a.get("epg", "epg")).toAbsolutePath() : media.resolveSibling("epg");
        EpgCatalog epgCatalog = EpgCatalog.load(epgDir);
        ChannelCatalog catalog = epgCatalog.rename(ChannelCatalog.load(media));
        long epoch = a.has("epoch-ms") ? Long.parseLong(a.get("epoch-ms", "0")) : EpgGenerator.defaultEpochMs();

        System.out.println("==============================================================");
        System.out.println(" M11 simulacioni serveri – media: " + media);
        System.out.println(" EPG katalog: " + epgDir);
        System.out.println(" Kanali: " + catalog.channels().size());
        for (Channel c : catalog.channels()) {
            System.out.println("   " + c.number + "  " + c.name + "  (id " + c.id + ", program_number " + c.programNumber
                    + ", petlja " + catalog.durationSecOf(c) + " s" + (c.showTitle == null ? "" : ", „" + c.showTitle + "“")
                    + ")");
            for (EpgCatalog.Show s : epgCatalog.showsOf(c.id)) {
                System.out.println("        + „" + s.title + "“ (" + s.minutes + " min" + (s.image == null ? ", bez slike" : "") + ")");
            }
        }
        System.out.println("==============================================================");

        if (role.equals("all") || role.equals("rtsp")) {
            RtspServer rtsp = new RtspServer(catalog, new LiveClock(epoch, catalog.durationSec * 1000L), rtspPort);
            rtsp.preload();
            rtsp.start();
            new AdminServer(rtsp, adminPort).start();
            System.out.println(" RTSP:  rtsp://" + host + ":" + rtspPort + "/ch1/low  (sa hosta: rtsp://127.0.0.1:" + rtspPort + "/ch1/low)");
            System.out.println(" Admin: http://127.0.0.1:" + adminPort + "/admin/outage?channel=ch1&seconds=10");
        }
        if (role.equals("all") || role.equals("rest")) {
            RestServer rest = new RestServer(catalog, restPort, "rtsp://" + host + ":" + rtspPort, epoch, epgCatalog);
            rest.start();
            System.out.println(" REST:  http://127.0.0.1:" + restPort + "/api/services   (iz emulatora: http://" + host + ":" + restPort + ")");
        }
        System.out.println(" Zaustavljanje: Ctrl+C");
        Log.i("MAIN", "serveri pokrenuti");
        Thread.currentThread().join();
    }
}
