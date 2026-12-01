package m11.nativecore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import m11.core.api.Ack;
import m11.core.api.Iptv;
import m11.core.api.IptvApi;
import m11.core.api.IptvListener;
import m11.core.api.Outcome;
import m11.core.model.EpgEvent;
import m11.core.model.ErrorCode;
import m11.core.model.Notice;
import m11.core.model.NowNext;
import m11.core.model.PlaybackMode;
import m11.core.model.PlaybackStatus;
import m11.core.model.Quality;
import m11.core.model.Service;
import m11.core.model.StreamInfo;
import m11.core.platform.Diag;
import m11.core.playback.PlaybackController;
import m11.core.playback.PlayerPort;
import m11.core.ts.PatTable;
import m11.core.ts.PmtTable;

/**
 * IPTV API (ugovor {@link Iptv}) čija je logika u nativnom middleware-u (C++). Ova klasa samo prevodi pozive i
 * događaje preko {@link NativeBridge} (jedina JNI granica) i pravi iste modele ({@link PlaybackStatus},
 * {@link Service}…) koje korisnički interfejs koristi i za Java ulaz.
 *
 * <p>Sve funkcije Java ulaza: katalog i EPG, promena servisa i zapping, reprodukcija (LIVE, pauza, nastavak,
 * ODLOŽENO, Go LIVE), promena kvaliteta, prekid i oporavak, zvuk i tehnički panel (sopstveni PAT/PMT parser u C++).
 */
public final class NativeIptvApi implements Iptv {
    /** Priprema playera nad izvorom čitanja nativnog bafera (u aplikaciji: ExoPlayerAdapter.prepareSource). */
    public interface SourcePlayer {
        void prepare(long token, Reader reader, long keyPts, boolean playWhenReady);
    }

    /** Izvor MPEG-TS-a iz nativnog bafera; kodovi kao TimeshiftBuffer.read. */
    public interface Reader {
        int read(byte[] dst, int off, int len, long timeoutMs) throws InterruptedException;
    }

    private static final String TAG = "API-C++";
    private static final IptvApi.State[] STATES = IptvApi.State.values();
    private static final IptvApi.Command[] COMMANDS = IptvApi.Command.values();
    private static final Outcome[] OUTCOMES = Outcome.values();
    private static final ErrorCode[] ERRORS = ErrorCode.values();
    private static final Notice[] NOTICES = Notice.values();
    private static final PlaybackMode[] MODES = PlaybackMode.values();
    private static final Quality[] QUALITIES = Quality.values();
    private static final StreamInfo.PsiState[] PSI_STATES = StreamInfo.PsiState.values();

    private final Diag diag;
    private final PlayerPort player;
    private final SourcePlayer sourcePlayer;
    private final NativeBridge bridge;
    private final List<IptvListener> listeners = new CopyOnWriteArrayList<>();
    private volatile PlaybackStatus status;
    private volatile List<Service> services = Collections.emptyList();
    private volatile PlaybackController.VolumeOutput volumeOutput;
    private volatile StreamInfo streamInfo;

    public NativeIptvApi(NativeBridge.Config config, PlayerPort player, SourcePlayer sourcePlayer, Diag diag) {
        this.diag = diag;
        this.player = player;
        this.sourcePlayer = sourcePlayer;
        this.bridge = new NativeBridge(new Callbacks(), config);
        player.setEvents(new PlayerPort.Events() {
            @Override
            public void onFirstFrame(long token) {
                bridge.onFirstFrame(token);
            }

            @Override
            public void onReadExpired(long token) {
                bridge.onReadExpired(token);
            }

            @Override
            public void onPlaybackError(long token, String message) {
                bridge.onPlaybackError(token, message);
            }
        });
        diag.i(TAG, "nativni middleware: " + NativeBridge.version());
    }

    private static Ack ack(long r) {
        return r > 0 ? Ack.accepted(r) : Ack.rejected(ERRORS[(int) (-r - 1)]);
    }

    private Service byId(String id) {
        if (id == null) return null;
        for (Service s : services) if (s.id.equals(id)) return s;
        return null;
    }

    // ================================================================== slušaoci i upiti
    @Override public void subscribe(IptvListener l) { listeners.add(l); }
    @Override public void unsubscribe(IptvListener l) { listeners.remove(l); }
    @Override public IptvApi.State state() { return STATES[bridge.state()]; }
    @Override public PlaybackStatus getStatus() { return status; }
    @Override public List<Service> getServices() { return services; }
    @Override public StreamInfo getStreamInfo() { return streamInfo; }

    @Override
    public NowNext getNowNext(String serviceId) {
        List<EpgEvent> two = events(bridge.getNowNext(serviceId));
        return new NowNext(two.get(0), two.get(1), bridge.isEpgStale());
    }

    @Override
    public List<EpgEvent> getEpg(String serviceId, long fromUtcMs, long toUtcMs) {
        return Collections.unmodifiableList(events(bridge.getEpg(serviceId, fromUtcMs, toUtcMs)));
    }

    /** Object[]{String[] po 5, long[] po 2} iz NativeBridge-a → emisije; id null = nema emisije (null u listi). */
    private static List<EpgEvent> events(Object[] raw) {
        String[] s = (String[]) raw[0];
        long[] t = (long[]) raw[1];
        List<EpgEvent> out = new ArrayList<>(t.length / 2);
        for (int i = 0; i < t.length / 2; i++) {
            out.add(s[i * 5] == null ? null
                    : new EpgEvent(s[i * 5], s[i * 5 + 1], s[i * 5 + 2], t[i * 2], t[i * 2 + 1], s[i * 5 + 3], s[i * 5 + 4]));
        }
        return out;
    }
    @Override public Service adjacentService(String from, int direction) { return byId(bridge.adjacentServiceId(from, direction)); }
    @Override public Service serviceByNumber(int number) { return byId(bridge.serviceIdByNumber(number)); }
    @Override public void reportInvalidNumber() { bridge.reportInvalidNumber(); }
    @Override public boolean isEpgStale() { return bridge.isEpgStale(); }

    @Override
    public void setVolumeOutput(PlaybackController.VolumeOutput out) {
        volumeOutput = out;
        bridge.applyVolume();
    }

    // ================================================================== životni ciklus
    @Override public Ack initialize() { return ack(bridge.initialize()); }
    @Override public void endTvSession() { bridge.endTvSession(); }

    @Override
    public Ack release() {
        Ack a = state() == IptvApi.State.CLOSED ? Ack.rejected(ErrorCode.INVALID_STATE) : Ack.accepted(-1);
        bridge.destroy();
        return a;
    }

    // ================================================================== servisi i EPG
    @Override public Ack refreshServices() { return ack(bridge.refreshServices()); }
    @Override public Ack refreshEpg() { return ack(bridge.refreshEpg()); }
    @Override public Ack ensureEpgFresh() { return ack(bridge.ensureEpgFresh()); }

    // ================================================================== izbor servisa
    @Override public Ack tuneDefault() { return ack(bridge.tuneDefault()); }
    @Override public Ack tune(String serviceId) { return ack(bridge.tune(serviceId)); }
    @Override public Ack tuneNumber(int number) { return ack(bridge.tuneNumber(number)); }
    @Override public Ack zap(int direction) { return ack(bridge.zap(direction)); }

    // ================================================================== reprodukcija (koraci 9–10)
    @Override public Ack pause() { return ack(bridge.pause()); }
    @Override public Ack resume() { return ack(bridge.resume()); }
    @Override public Ack goLive() { return ack(bridge.goLive()); }
    @Override public Ack setQuality(Quality q) { return q == null ? Ack.rejected(ErrorCode.INVALID_STATE) : ack(bridge.setQuality(q.ordinal())); }

    // ================================================================== zvuk
    @Override public Ack volumeStep(int direction) { return ack(bridge.volumeStep(direction)); }
    @Override public Ack setVolume(int level) { return ack(bridge.setVolume(level)); }
    @Override public Ack setMuted(boolean muted) { return ack(bridge.setMuted(muted)); }
    @Override public Ack toggleMute() { return ack(bridge.toggleMute()); }

    // ================================================================== događaji iz C++-a (nit petlje)
    private final class Callbacks implements NativeBridge.Callbacks {
        @Override
        public void onStatus(String serviceId, long sessionId, long routeId, int mode, long lagMs, boolean atLive,
                             int playingQuality, int selectedQuality, int pendingQuality, boolean tuning, int volume,
                             boolean muted, boolean videoAvailable, boolean signalLost, long bufferedMs) {
            PlaybackStatus s = new PlaybackStatus(serviceId, sessionId, routeId, mode < 0 ? null : MODES[mode], lagMs,
                    atLive, q(playingQuality), q(selectedQuality), q(pendingQuality), tuning, volume, muted,
                    videoAvailable, signalLost, bufferedMs);
            status = s;
            for (IptvListener l : listeners) l.statusChanged(s);
        }

        private Quality q(int ordinal) {
            return ordinal < 0 ? null : QUALITIES[ordinal];
        }

        @Override
        public void onServices(String[] ids, int[] numbers, String[] names, int[] programNumbers, String[] locators) {
            List<Service> list = new ArrayList<>(ids.length);
            for (int i = 0; i < ids.length; i++) {
                Map<Quality, String> loc = new EnumMap<>(Quality.class);
                for (int k = 0; k < QUALITIES.length; k++) {
                    String u = locators[i * 3 + k];
                    if (u != null) loc.put(QUALITIES[k], u);
                }
                list.add(new Service(ids[i], numbers[i], names[i], programNumbers[i], loc));
            }
            services = Collections.unmodifiableList(list);
            for (IptvListener l : listeners) l.servicesChanged(services);
        }

        @Override
        public void onOperationFinished(long requestId, int command, int outcome, int error) {
            for (IptvListener l : listeners) {
                l.operationFinished(requestId, COMMANDS[command], OUTCOMES[outcome], error < 0 ? null : ERRORS[error]);
            }
        }

        @Override
        public void onNotice(int notice, boolean active) {
            for (IptvListener l : listeners) l.notice(NOTICES[notice], active);
        }

        @Override
        public void onEpgChanged() {
            for (IptvListener l : listeners) l.epgChanged();
        }

        @Override
        public void onStreamInfo(String serviceId, int quality, int psiState, int[] pat, int[] pmt, int expectedProgram,
                                 int crcErrors, long rtpPackets, long rtpLost, long bitrateBps, long bufferedMs,
                                 long bufferCapacityMs) {
            StreamInfo si = null;
            if (serviceId != null) {
                PatTable patTable = null;
                if (pat != null) {
                    Map<Integer, Integer> programs = new LinkedHashMap<>();
                    for (int i = 3; i + 1 < pat.length; i += 2) programs.put(pat[i], pat[i + 1]);
                    patTable = new PatTable(pat[0], pat[1], programs, pat[2]);
                }
                PmtTable pmtTable = null;
                if (pmt != null) {
                    List<PmtTable.Stream> streams = new ArrayList<>();
                    for (int i = 4; i + 1 < pmt.length; i += 2) streams.add(new PmtTable.Stream(pmt[i], pmt[i + 1]));
                    pmtTable = new PmtTable(pmt[0], pmt[1], pmt[2], pmt[3], streams);
                }
                si = new StreamInfo(serviceId, QUALITIES[quality], PSI_STATES[psiState], patTable, pmtTable,
                        expectedProgram, crcErrors, rtpPackets, rtpLost, bitrateBps, bufferedMs, bufferCapacityMs);
            }
            streamInfo = si;
            for (IptvListener l : listeners) l.streamInfoChanged(si);
        }

        @Override
        public void onVolumeOutput(float volume) {
            PlaybackController.VolumeOutput out = volumeOutput;
            if (out != null) out.apply(volume); else player.setVolume(volume);
        }

        @Override
        public void playerPrepare(long token, long readerId, long keyPts, boolean play) {
            sourcePlayer.prepare(token, (dst, off, len, timeoutMs) -> bridge.read(readerId, dst, off, len, timeoutMs),
                    keyPts, play);
        }

        @Override
        public void playerPlay() {
            player.play();
        }

        @Override
        public void playerPause() {
            player.pause();
        }

        @Override
        public void playerStop() {
            player.stop();
        }

        @Override
        public long playerCurrentPts() {
            return player.currentPts();
        }
    }
}
