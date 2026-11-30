package rs.m11.iptv.player;

/**
 * Izvor MPEG-TS-a za player: Timeshift bafer Java middleware-a ili, kroz JNI, bafer nativnog middleware-a.
 * Kodovi rezultata su isti kao kod {@code TimeshiftBuffer.read}.
 */
public interface TsSource {
    /** Nema još novih podataka; upis se nastavlja (nije kraj toka). */
    int WAIT = 0;
    /** Čitač je zatvoren (nova sesija ili kraj). */
    int CLOSED = -1;
    /** Pozicija čitanja je prepisana. */
    int EXPIRED = -2;

    /**
     * Čita do {@code len} bajtova, čekajući najviše {@code timeoutMs} na nove podatke.
     *
     * @return broj bajtova (&gt; 0), {@link #WAIT}, {@link #CLOSED} ili {@link #EXPIRED}
     */
    int read(byte[] dst, int off, int len, long timeoutMs) throws InterruptedException;
}
