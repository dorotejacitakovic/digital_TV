package m11.core.platform;

/**
 * XC-01 Dijagnostika (NFR-011): beleži ishode operacija, greške, prelaze stanja i granice bafera.
 * Ne menja domensko stanje. Na Androidu implementacija piše u Logcat (tag M11), na JVM-u na standardni izlaz.
 */
public interface Diag {
    void log(char level, String tag, String msg);

    default void i(String tag, String msg) {
        log('I', tag, msg);
    }

    default void w(String tag, String msg) {
        log('W', tag, msg);
    }

    default void e(String tag, String msg) {
        log('E', tag, msg);
    }

    Diag STDOUT = (level, tag, msg) -> System.out.println(level + "/M11-" + tag + ": " + msg);

    Diag NONE = (level, tag, msg) -> { };
}
