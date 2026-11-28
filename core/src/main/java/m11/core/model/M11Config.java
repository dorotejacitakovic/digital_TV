package m11.core.model;

/**
 * Konfigurabilne vrednosti (odgovori na pitanja v0.1). Brojevi označeni kao „posle probe“ potvrđuju se merenjem
 * na emulatoru (D23); ovde su početne vrednosti.
 */
public final class M11Config {
    /** Adresa OTT MW REST servera; iz emulatora host je 10.0.2.2 (odgovori t. 25). */
    public String restBaseUrl = "http://10.0.2.2:8080";
    public int restTimeoutMs = 4_000;
    /** Kapacitet bafera u medijskom vremenu (t. 13, TR-027); za demonstraciju prepisivanja može 15 000. */
    public long bufferCapacityMs = 60_000;
    /** Zaštitna granica memorije bafera. */
    public long bufferMaxBytes = 96L << 20;
    /** Zaostatak ispod praga prikazuje se kao LIVE (t. 13, FR-029.04). */
    public long liveThresholdMs = 2_000;
    /** Podrazumevani kvalitet pri prvom pokretanju (t. 19, FR-006.03). */
    public Quality defaultQuality = Quality.MEDIUM;
    public int rtspTimeoutMs = 4_000;
    /** Rok za promenu servisa do prve slike (t. 24: cilj 3 s; rok za neuspeh je duži). */
    public long tuneTimeoutMs = 8_000;
    /** Rok za promenu kvaliteta (t. 15). */
    public long qualityTimeoutMs = 5_000;
    /** Prekid prijema: 3 s bez RTP paketa (t. 18). */
    public long receiveLossTimeoutMs = 3_000;
    /** Ponovni pokušaji: svakih 2 s tokom prvih 30 s, zatim svakih 10 s (t. 18). */
    public long retryFastMs = 2_000;
    public long retryFastWindowMs = 30_000;
    public long retrySlowMs = 10_000;
    /** PAT/PMT nisu primljeni posle 5 s (t. 22). */
    public long psiTimeoutMs = 5_000;
    /** EPG: horizont 24 h, osvežavanje ako su podaci stariji od 5 min (t. 12). */
    public long epgHorizonMs = 24L * 3600_000;
    public long epgMaxAgeMs = 5 * 60_000;
    /** Ponovno učitavanje kataloga kad REST nije dostupan pri pokretanju (t. 19). */
    public long catalogRetryMs = 5_000;
    /** Zvuk: 0–100, korak 5, početno 50 (t. 21). */
    public int volumeStep = 5;
    public int initialVolume = 50;
    /** Osvežavanje statusa (zaostatak) svake sekunde (t. 13, FR-029.02). */
    public long statusTickMs = 1_000;
    /** RTP preko RTSP TCP veze (interleaved) – radi u emulatoru bez preusmeravanja portova (t. 10). */
    public boolean rtpOverTcp = true;
}
