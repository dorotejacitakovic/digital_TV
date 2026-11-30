package m11.nativecore;

/**
 * Provera nativnog DTV middleware-a (libm11native.so, C++17) pri startu aplikacije. Bez sopstvenih native metoda:
 * jedina JNI granica je {@link NativeBridge} (TR-N03); učitavanje biblioteke upisuje „C++: libm11native učitan“.
 */
public final class NativeLib {
    private NativeLib() {}

    /** Verzija biblioteke, standard C++-a, ABI i verzija kompajlera. */
    public static String version() {
        return NativeBridge.version();
    }
}
