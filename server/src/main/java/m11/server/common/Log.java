package m11.server.common;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** Jednostavan dijagnostički izlaz servera (vreme, komponenta, poruka). */
public final class Log {
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static volatile boolean quiet = false;

    private Log() {}

    public static void setQuiet(boolean q) {
        quiet = q;
    }

    public static void i(String tag, String msg) {
        if (!quiet) System.out.println(LocalTime.now().format(FMT) + " I/" + tag + ": " + msg);
    }

    public static void w(String tag, String msg) {
        System.out.println(LocalTime.now().format(FMT) + " W/" + tag + ": " + msg);
    }

    public static void e(String tag, String msg, Throwable t) {
        System.out.println(LocalTime.now().format(FMT) + " E/" + tag + ": " + msg + (t != null ? " – " + t : ""));
    }
}
