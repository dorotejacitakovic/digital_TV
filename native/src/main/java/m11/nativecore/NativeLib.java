package m11.nativecore;

/**
 * Ulaz u nativni DTV middleware (libm11native.so, C++17). Biblioteka se učitava pri prvom korišćenju klase;
 * JNI_OnLoad tada upisuje „C++: libm11native učitan“ u Logcat (tag M11).
 */
public final class NativeLib {
    static {
        System.loadLibrary("m11native");
    }

    private NativeLib() {}

    /** Verzija biblioteke, standard C++-a, ABI i verzija kompajlera. */
    public static native String version();
}
