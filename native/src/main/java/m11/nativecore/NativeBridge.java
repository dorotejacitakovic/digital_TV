package m11.nativecore;

/**
 * Jedina JNI granica nativnog middleware-a (TR-N03): sve {@code native} metode i svi povratni pozivi iz C++-a su u
 * ovoj klasi. Povratni pozivi stižu iz niti middleware-a (C++ petlja prikačena na JVM) i prosleđuju se
 * {@link Callbacks} objektu; čitanje bafera ({@link #read}) poziva nit playera.
 *
 * <p>Komande vraćaju {@code long}: &gt; 0 je RequestId (prihvaćeno), inače {@code −(ErrorCode.ordinal() + 1)}.
 * Ordinali enuma (stanje, komanda, ishod, greška, obaveštenje, režim, kvalitet) isti su kao u modulu :core.
 */
public final class NativeBridge {
    static {
        System.loadLibrary("m11native");
    }

    /** Događaji nativnog middleware-a ka Java strani (NativeIptvApi). */
    public interface Callbacks {
        void onStatus(String serviceId, long sessionId, long routeId, int mode, long lagMs, boolean atLive,
                      int playingQuality, int selectedQuality, int pendingQuality, boolean tuning, int volume,
                      boolean muted, boolean videoAvailable, boolean signalLost, long bufferedMs);

        void onServices(String[] ids, int[] numbers, String[] names, int[] programNumbers, String[] locators);

        void onOperationFinished(long requestId, int command, int outcome, int error);

        void onNotice(int notice, boolean active);

        void onEpgChanged();

        void onVolumeOutput(float volume);

        /**
         * Tehnički panel (MW-12). serviceId null = nema aktivnog toka. pat: {tsid, verzija, NIT PID,
         * (program, PMT PID)…}, pmt: {program, PMT PID, verzija, PCR PID, (stream_type, PID)…}; null = nije primljena.
         */
        void onStreamInfo(String serviceId, int quality, int psiState, int[] pat, int[] pmt, int expectedProgram,
                          int crcErrors, long rtpPackets, long rtpLost, long bitrateBps, long bufferedMs,
                          long bufferCapacityMs);

        void playerPrepare(long token, long readerId, long keyPts, boolean play);

        void playerPlay();

        void playerPause();

        void playerStop();

        /** PTS (90 kHz) kadra koji se trenutno prikazuje, ili -1. */
        long playerCurrentPts();
    }

    /** Podešavanja (iste vrednosti kao M11Config Java middleware-a). */
    public static final class Config {
        public String restBaseUrl = "http://10.0.2.2:8080";
        public int restTimeoutMs = 4_000;
        public int rtspTimeoutMs = 4_000;
        public long tuneTimeoutMs = 8_000;
        public long receiveLossTimeoutMs = 3_000;
        public long bufferCapacityMs = 60_000;
        public long bufferMaxBytes = 96L << 20;
        public long catalogRetryMs = 5_000;
        public int volumeStep = 5;
        public int initialVolume = 50;
        public long statusTickMs = 1_000;
        public long liveThresholdMs = 2_000;
        public long qualityTimeoutMs = 5_000;
        public long retryFastMs = 2_000;
        public long retryFastWindowMs = 30_000;
        public long retrySlowMs = 10_000;
        public long psiTimeoutMs = 5_000;
    }

    private final Callbacks callbacks;
    private volatile long handle;

    public NativeBridge(Callbacks callbacks, Config c) {
        this.callbacks = callbacks;
        this.handle = nativeCreate(this, c.restBaseUrl, c.restTimeoutMs, c.rtspTimeoutMs, c.tuneTimeoutMs,
                c.receiveLossTimeoutMs, c.bufferCapacityMs, c.bufferMaxBytes, c.catalogRetryMs, c.volumeStep,
                c.initialVolume, c.statusTickMs, c.liveThresholdMs, c.qualityTimeoutMs, c.retryFastMs,
                c.retryFastWindowMs, c.retrySlowMs, c.psiTimeoutMs);
        if (handle == 0) throw new IllegalStateException("nativni middleware nije napravljen");
    }

    /** Verzija biblioteke, standard C++-a, ABI i verzija kompajlera. */
    public static native String version();

    // ------------------------------------------------------------------ komande i upiti (bilo koja nit)
    public int state() { return nativeState(handle); }
    public long initialize() { return nativeInitialize(handle); }
    public long refreshServices() { return nativeRefreshServices(handle); }
    public long refreshEpg() { return nativeRefreshEpg(handle); }
    public long ensureEpgFresh() { return nativeEnsureEpgFresh(handle); }
    public boolean isEpgStale() { return nativeIsEpgStale(handle); }

    /**
     * Emisije servisa u intervalu: Object[]{String[] (id, serviceId, naslov, opis|null, slika|null – po 5 za svaku emisiju),
     * long[] (početak, kraj – po 2)}.
     */
    public Object[] getEpg(String serviceId, long fromUtcMs, long toUtcMs) {
        return nativeGetEpg(handle, serviceId, fromUtcMs, toUtcMs);
    }

    /** Tekuća i sledeća emisija u istom formatu kao {@link #getEpg}, uvek dva mesta; id null = nema emisije. */
    public Object[] getNowNext(String serviceId) { return nativeGetNowNext(handle, serviceId); }
    public long tune(String serviceId) { return nativeTune(handle, serviceId); }
    public long tuneDefault() { return nativeTuneDefault(handle); }
    public long tuneNumber(int number) { return nativeTuneNumber(handle, number); }
    public long zap(int direction) { return nativeZap(handle, direction); }
    public long pause() { return nativePause(handle); }
    public long resume() { return nativeResume(handle); }
    public long goLive() { return nativeGoLive(handle); }
    public long setQuality(int quality) { return nativeSetQuality(handle, quality); }
    public long volumeStep(int direction) { return nativeVolumeStep(handle, direction); }
    public long setVolume(int level) { return nativeSetVolume(handle, level); }
    public long setMuted(boolean muted) { return nativeSetMuted(handle, muted); }
    public long toggleMute() { return nativeToggleMute(handle); }
    public void reportInvalidNumber() { nativeReportInvalidNumber(handle); }
    public void endTvSession() { nativeEndTvSession(handle); }
    public void applyVolume() { nativeApplyVolume(handle); }
    public String adjacentServiceId(String from, int direction) { return nativeAdjacentServiceId(handle, from, direction); }
    public String serviceIdByNumber(int number) { return nativeServiceIdByNumber(handle, number); }

    /** Čitanje nativnog Timeshift bafera (nit playera). Kodovi kao TimeshiftBuffer.read: &gt;0, 0, −1, −2. */
    public int read(long readerId, byte[] dst, int off, int len, long timeoutMs) {
        return nativeRead(handle, readerId, dst, off, len, timeoutMs);
    }

    public void onFirstFrame(long token) { nativeOnFirstFrame(handle, token); }
    public void onReadExpired(long token) { nativeOnReadExpired(handle, token); }
    public void onPlaybackError(long token, String message) { nativeOnPlaybackError(handle, token, message); }

    /** Kraj: release u C++-u (rute, niti, bafer), pa brisanje globalnih referenci (NFR-N04). */
    public synchronized void destroy() {
        long h = handle;
        handle = 0;
        if (h != 0) nativeDestroy(h);
    }

    // ------------------------------------------------------------------ povratni pozivi iz C++-a (nit petlje)
    @SuppressWarnings("unused")
    private void onStatus(String serviceId, long sessionId, long routeId, int mode, long lagMs, boolean atLive,
                          int playingQuality, int selectedQuality, int pendingQuality, boolean tuning, int volume,
                          boolean muted, boolean videoAvailable, boolean signalLost, long bufferedMs) {
        callbacks.onStatus(serviceId, sessionId, routeId, mode, lagMs, atLive, playingQuality, selectedQuality,
                pendingQuality, tuning, volume, muted, videoAvailable, signalLost, bufferedMs);
    }

    @SuppressWarnings("unused")
    private void onServices(String[] ids, int[] numbers, String[] names, int[] programNumbers, String[] locators) {
        callbacks.onServices(ids, numbers, names, programNumbers, locators);
    }

    @SuppressWarnings("unused")
    private void onOperationFinished(long requestId, int command, int outcome, int error) {
        callbacks.onOperationFinished(requestId, command, outcome, error);
    }

    @SuppressWarnings("unused")
    private void onNotice(int notice, boolean active) { callbacks.onNotice(notice, active); }

    @SuppressWarnings("unused")
    private void onEpgChanged() { callbacks.onEpgChanged(); }

    @SuppressWarnings("unused")
    private void onVolumeOutput(float volume) { callbacks.onVolumeOutput(volume); }

    @SuppressWarnings("unused")
    private void onStreamInfo(String serviceId, int quality, int psiState, int[] pat, int[] pmt, int expectedProgram,
                              int crcErrors, long rtpPackets, long rtpLost, long bitrateBps, long bufferedMs,
                              long bufferCapacityMs) {
        callbacks.onStreamInfo(serviceId, quality, psiState, pat, pmt, expectedProgram, crcErrors, rtpPackets, rtpLost,
                bitrateBps, bufferedMs, bufferCapacityMs);
    }

    @SuppressWarnings("unused")
    private void playerPrepare(long token, long readerId, long keyPts, boolean play) {
        callbacks.playerPrepare(token, readerId, keyPts, play);
    }

    @SuppressWarnings("unused")
    private void playerPlay() { callbacks.playerPlay(); }

    @SuppressWarnings("unused")
    private void playerPause() { callbacks.playerPause(); }

    @SuppressWarnings("unused")
    private void playerStop() { callbacks.playerStop(); }

    @SuppressWarnings("unused")
    private long playerCurrentPts() { return callbacks.playerCurrentPts(); }

    // ------------------------------------------------------------------ native metode
    private static native long nativeCreate(NativeBridge self, String restUrl, int restTimeoutMs, int rtspTimeoutMs,
                                            long tuneTimeoutMs, long receiveLossTimeoutMs, long bufferCapacityMs,
                                            long bufferMaxBytes, long catalogRetryMs, int volumeStep,
                                            int initialVolume, long statusTickMs, long liveThresholdMs,
                                            long qualityTimeoutMs, long retryFastMs, long retryFastWindowMs,
                                            long retrySlowMs, long psiTimeoutMs);
    private static native void nativeDestroy(long h);
    private static native int nativeState(long h);
    private static native long nativeInitialize(long h);
    private static native long nativeRefreshServices(long h);
    private static native long nativeRefreshEpg(long h);
    private static native long nativeEnsureEpgFresh(long h);
    private static native boolean nativeIsEpgStale(long h);
    private static native Object[] nativeGetEpg(long h, String serviceId, long fromUtcMs, long toUtcMs);
    private static native Object[] nativeGetNowNext(long h, String serviceId);
    private static native long nativeTune(long h, String serviceId);
    private static native long nativeTuneDefault(long h);
    private static native long nativeTuneNumber(long h, int number);
    private static native long nativeZap(long h, int direction);
    private static native long nativePause(long h);
    private static native long nativeResume(long h);
    private static native long nativeGoLive(long h);
    private static native long nativeSetQuality(long h, int quality);
    private static native long nativeVolumeStep(long h, int direction);
    private static native long nativeSetVolume(long h, int level);
    private static native long nativeSetMuted(long h, boolean muted);
    private static native long nativeToggleMute(long h);
    private static native void nativeReportInvalidNumber(long h);
    private static native void nativeEndTvSession(long h);
    private static native void nativeApplyVolume(long h);
    private static native String nativeAdjacentServiceId(long h, String from, int direction);
    private static native String nativeServiceIdByNumber(long h, int number);
    private static native int nativeRead(long h, long readerId, byte[] dst, int off, int len, long timeoutMs);
    private static native void nativeOnFirstFrame(long h, long token);
    private static native void nativeOnReadExpired(long h, long token);
    private static native void nativeOnPlaybackError(long h, long token, String message);
}
