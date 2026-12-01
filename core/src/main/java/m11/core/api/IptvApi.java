package m11.core.api;

import m11.core.buffer.TimeshiftBuffer;
import m11.core.model.EpgEvent;
import m11.core.model.ErrorCode;
import m11.core.model.M11Config;
import m11.core.model.Notice;
import m11.core.model.NowNext;
import m11.core.model.PlaybackMode;
import m11.core.model.PlaybackStatus;
import m11.core.model.Quality;
import m11.core.model.Service;
import m11.core.model.StreamInfo;
import m11.core.platform.Clock;
import m11.core.platform.Diag;
import m11.core.platform.Http;
import m11.core.platform.Scheduler;
import m11.core.playback.PlaybackController;
import m11.core.playback.PlayerPort;
import m11.core.service.EpgManager;
import m11.core.service.RestClient;
import m11.core.service.ServiceManager;
import m11.core.session.MediaRoute;
import m11.core.session.SessionManager;
import m11.core.stream.StreamInfoTracker;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MW-01 IPTV API – javna granica DTV jezgra prema aplikaciji (API 9.2) i SC-01 API State Machine.
 *
 * <p>Fasada prima korisničke komande, odmah vraća {@link Ack} (prihvaćeno ili odbijeno uz razlog) i kasnije šalje
 * tačno jedan {@code operationFinished} za svaki prihvaćeni zahtev (TR-008). Arbitraža (FR-046, D19, t. 17):
 * promena servisa ima prioritet i otkazuje promenu kvaliteta; noviji tune zamenjuje stariji; Pause i promena
 * kvaliteta se međusobno isključuju (FR-033.03/04); tokom promene servisa Pause i kvalitet se odbijaju (P3).
 *
 * <p>Sve se izvršava u jednoj niti middleware-a (event loop), pa je redosled događaja deterministički.
 * Javne metode su bezbedne za poziv iz bilo koje niti i ne čekaju mrežu (NFR-001).
 */
public final class IptvApi implements Iptv {
    public enum State { NEW, INITIALIZING, READY, OPERATION_PENDING, RELEASING, CLOSED }

    public enum Command { INITIALIZE, REFRESH_SERVICES, REFRESH_EPG, TUNE, PAUSE, RESUME, GO_LIVE, SET_QUALITY, VOLUME, RELEASE }

    private static final String TAG = "API";
    private final M11Config cfg;
    private final Diag diag;
    private final Clock clock;
    private final Scheduler.Executor mw;
    private final ExecutorService io;
    private final RestClient rest;
    private final ServiceManager services = new ServiceManager();
    private final EpgManager epg = new EpgManager();
    private final TimeshiftBuffer buffer;
    private final PlaybackController playback;
    private final StreamInfoTracker streamInfo;
    private final SessionManager session;
    private final List<IptvListener> listeners = new CopyOnWriteArrayList<>();

    private volatile State state = State.NEW;
    private volatile PlaybackStatus status;
    private volatile List<Service> servicesSnapshot = Collections.emptyList();
    private volatile StreamInfo streamInfoSnapshot;
    private long nextRequestId = 1;
    private long pendingId = -1;
    private Command pendingCmd;
    private final Set<Notice> activeNotices = EnumSet.noneOf(Notice.class);
    private Scheduler.Cancellable tick, epgTimer, epgReload, catalogRetry;
    /** Posle kraja emisije EPG se ponovo učitava (server tada daje novi raspored kanala) – uz malu rezervu za razliku satova. */
    static final long EPG_RELOAD_AFTER_CHANGE_MS = 1500;

    /** Produkciona konfiguracija: HTTP preko HttpURLConnection, RTSP rute preko {@link MediaRoute}. */
    public IptvApi(M11Config cfg, PlayerPort player, Diag diag) {
        this(cfg, player, diag, Clock.SYSTEM, Http.URL_CONNECTION, null);
    }

    public IptvApi(M11Config cfg, PlayerPort player, Diag diag, Clock clock, Http http,
                   SessionManager.RouteFactory routeFactory) {
        this.cfg = cfg;
        this.diag = diag;
        this.clock = clock;
        this.mw = new Scheduler.Executor("m11-mw");
        this.io = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "m11-io");
            t.setDaemon(true);
            return t;
        });
        this.rest = new RestClient(cfg.restBaseUrl, http, cfg.restTimeoutMs, diag);
        this.buffer = new TimeshiftBuffer(cfg.bufferCapacityMs, cfg.bufferMaxBytes, diag);
        this.playback = new PlaybackController(buffer, player, diag, cfg.liveThresholdMs, cfg.initialVolume);
        this.streamInfo = new StreamInfoTracker(cfg, mw, diag, buffer);
        SessionManager.RouteFactory rf = routeFactory != null ? routeFactory
                : (id, s, q) -> new MediaRoute(id, s.id, q, s.locator(q), clock, diag, cfg.rtspTimeoutMs, cfg.receiveLossTimeoutMs);
        this.session = new SessionManager(cfg, mw, io, clock, diag, buffer, playback, streamInfo, rf);
        session.setNoticeSinks(this::showNotice, this::clearNotice);
        session.setChangeListener(this::publishStatus);
        playback.setNoticeSink(this::showNotice);
        streamInfo.setChangeListener(this::publishStreamInfo);
        player.setEvents(new PlayerPort.Events() {
            @Override
            public void onFirstFrame(long token) {
                mw.schedule(() -> {
                    playback.onFirstFrame(token);
                    publishStatus();
                }, 0);
            }

            @Override
            public void onReadExpired(long token) {
                mw.schedule(() -> {
                    playback.onReadExpired(token);
                    publishStatus();
                }, 0);
            }

            @Override
            public void onPlaybackError(long token, String message) {
                mw.schedule(() -> {
                    playback.onPlaybackError(token, message);
                    publishStatus();
                }, 0);
            }
        });
    }

    // ================================================================== slušaoci i upiti (A10)

    public void subscribe(IptvListener l) {
        listeners.add(l);
    }

    public void unsubscribe(IptvListener l) {
        listeners.remove(l);
    }

    public State state() {
        return state;
    }

    /** Poslednje potvrđeno stanje, bez čekanja (API 9.2 getStatus). */
    public PlaybackStatus getStatus() {
        return status;
    }

    public List<Service> getServices() {
        return servicesSnapshot;
    }

    /** null ako nema aktivnog toka (NOT_AVAILABLE). */
    public StreamInfo getStreamInfo() {
        return streamInfoSnapshot;
    }

    public NowNext getNowNext(String serviceId) {
        return mw.call(() -> epg.nowNext(serviceId, clock.nowUtcMs()));
    }

    public List<EpgEvent> getEpg(String serviceId, long fromUtcMs, long toUtcMs) {
        return mw.call(() -> epg.events(serviceId, fromUtcMs, toUtcMs));
    }

    /**
     * Upit: susedni servis kružno (FR-008/009) od zadatog servisa, bez promene stanja. Aplikacija ga koristi da
     * zapping uputi kroz TIF (TvView.tune → onTune → tune), tako da ista komanda ide jednom putanjom.
     */
    public Service adjacentService(String fromServiceId, int direction) {
        return mw.call(() -> {
            Service from = fromServiceId != null ? services.byId(fromServiceId) : session.lastRequestedService();
            return services.adjacent(from, direction);
        });
    }

    public Service serviceByNumber(int number) {
        return mw.call(() -> services.byNumber(number));
    }

    /** FR-042: nevažeći broj – obaveštenje, aktivni servis ostaje. */
    public void reportInvalidNumber() {
        mw.call(() -> {
            showNotice(Notice.INVALID_NUMBER);
            return null;
        });
    }

    public boolean isEpgStale() {
        return mw.call(epg::isStale);
    }

    /** Pristup baferu za Playback Adapter (MW-10) na Androidu. */
    public TimeshiftBuffer buffer() {
        return buffer;
    }

    /** Na Androidu se jačina primenjuje kroz TvView.setStreamVolume → TIF sesija → player (t. 21). */
    public void setVolumeOutput(PlaybackController.VolumeOutput out) {
        mw.call(() -> {
            playback.setVolumeOutput(out);
            return null;
        });
    }

    // ================================================================== životni ciklus (A01–A03, A12–A13)

    /** A01: učitavanje kataloga (FR-006.01). Prvi tune se pokreće kroz TIF (onTune) ili {@link #tuneDefault()}. */
    public Ack initialize() {
        return mw.call(() -> {
            if (state != State.NEW) return Ack.rejected(ErrorCode.INVALID_STATE);
            long id = nextRequestId++;
            state = State.INITIALIZING;
            loadCatalog(id, true);
            if (tick == null) tick = mw.scheduleRepeating(this::onTick, cfg.statusTickMs);
            return Ack.accepted(id);
        });
    }

    private void loadCatalog(long id, boolean initializing) {
        io.execute(() -> {
            try {
                List<Service> list = rest.fetchServices();
                mw.schedule(() -> onCatalog(id, initializing, list, null), 0);
            } catch (Exception e) {
                mw.schedule(() -> onCatalog(id, initializing, null, e.getMessage()), 0);
            }
        });
    }

    private void onCatalog(long id, boolean initializing, List<Service> list, String error) {
        Command cmd = initializing ? Command.INITIALIZE : Command.REFRESH_SERVICES;
        if (state == State.CLOSED || state == State.RELEASING) return;
        if (list != null) {
            services.replace(list); // potpuna zamena (t. 12); aktivni servis se ne prekida
            servicesSnapshot = services.services();
            clearNotice(Notice.REST_UNAVAILABLE);
            if (initializing && state == State.INITIALIZING) state = State.READY; // A02
            if (catalogRetry != null) catalogRetry.cancel();
            notifyFinished(id, cmd, Outcome.SUCCESS, null);
            for (IptvListener l : listeners) l.servicesChanged(servicesSnapshot);
            refreshEpgInternal(nextRequestId++);
        } else {
            diag.w(TAG, "katalog nije dostupan: " + error);
            showNotice(Notice.REST_UNAVAILABLE); // FR-043.01; aktivna reprodukcija se nastavlja (FR-043.03)
            if (initializing && state == State.INITIALIZING) state = State.NEW; // A03: moguć ponovni initialize
            notifyFinished(id, cmd, Outcome.FAILED, ErrorCode.NETWORK_ERROR);
            if (!services.isLoaded()) { // t. 19: automatsko ponavljanje (i dugme „Pokušaj ponovo“ u UI-ju)
                if (catalogRetry != null) catalogRetry.cancel();
                catalogRetry = mw.schedule(() -> {
                    if (state == State.NEW) initialize();
                }, cfg.catalogRetryMs);
            }
        }
    }

    /** Poslednji TV ulaz je zatvoren. Katalog i API ostaju dostupni za sledeći onTune. */
    public void endTvSession() {
        mw.call(() -> {
            session.release();
            streamInfo.clear();
            buffer.release();
            clearNotice(Notice.NO_SIGNAL);
            publishStatus();
            publishStreamInfo();
            return null;
        });
    }

    /** A12/A13: završetak – otkazuju se aktivni zahtevi i oslobađaju resursi. */
    public Ack release() {
        Ack ack = mw.call(() -> {
            if (state == State.CLOSED || state == State.RELEASING) return Ack.rejected(ErrorCode.INVALID_STATE);
            long id = nextRequestId++;
            state = State.RELEASING;
            if (tick != null) tick.cancel();
            if (epgTimer != null) epgTimer.cancel();
            if (epgReload != null) epgReload.cancel();
            if (catalogRetry != null) catalogRetry.cancel();
            session.release(); // pending tune/kvalitet dobijaju CANCELLED
            streamInfo.clear();
            buffer.release();
            state = State.CLOSED;
            notifyFinished(id, Command.RELEASE, Outcome.SUCCESS, null);
            mw.schedule(listeners::clear, 50);
            return Ack.accepted(id);
        });
        io.shutdown();
        mw.schedule(mw::shutdown, 200);
        return ack;
    }

    // ================================================================== servisi i EPG (A10, SEQ-07)

    public Ack refreshServices() {
        return mw.call(() -> {
            if (state != State.READY && state != State.OPERATION_PENDING) return Ack.rejected(ErrorCode.INVALID_STATE);
            long id = nextRequestId++;
            loadCatalog(id, false);
            return Ack.accepted(id);
        });
    }

    public Ack refreshEpg() {
        return mw.call(() -> {
            if (state != State.READY && state != State.OPERATION_PENDING) return Ack.rejected(ErrorCode.INVALID_STATE);
            long id = nextRequestId++;
            refreshEpgInternal(id);
            return Ack.accepted(id);
        });
    }

    /** Pri otvaranju vodiča: osvežavanje samo ako su podaci stariji od 5 min ili neažurni (t. 12). */
    public Ack ensureEpgFresh() {
        return mw.call(() -> {
            if (!epg.needsRefresh(clock.nowUtcMs(), cfg.epgMaxAgeMs)) return Ack.rejected(ErrorCode.INVALID_STATE);
            long id = nextRequestId++;
            refreshEpgInternal(id);
            return Ack.accepted(id);
        });
    }

    private void refreshEpgInternal(long id) {
        long now = clock.nowUtcMs();
        long from = now - 3600_000L, to = now + cfg.epgHorizonMs;
        io.execute(() -> {
            try {
                List<EpgEvent> events = rest.fetchEpg(from, to);
                mw.schedule(() -> {
                    epg.replace(events, clock.nowUtcMs());
                    clearNotice(Notice.EPG_STALE);
                    notifyFinished(id, Command.REFRESH_EPG, Outcome.SUCCESS, null);
                    for (IptvListener l : listeners) l.epgChanged();
                    scheduleEpgChange();
                }, 0);
            } catch (Exception e) {
                mw.schedule(() -> {
                    diag.w(TAG, "EPG nije dostupan: " + e.getMessage());
                    epg.markStale(); // FR-043.02: postojeći podaci ostaju
                    if (epg.hasData()) showNotice(Notice.EPG_STALE); else showNotice(Notice.REST_UNAVAILABLE);
                    notifyFinished(id, Command.REFRESH_EPG, Outcome.FAILED, ErrorCode.NETWORK_ERROR);
                    for (IptvListener l : listeners) l.epgChanged();
                }, 0);
            }
        });
    }

    /**
     * FR-022.03: vremenski događaj na kraju tekuće emisije → ponovo now/next, a malo zatim i novo učitavanje EPG-a
     * (kanal emituje isti video u krug, pa server posle kraja emisije šalje novi raspored sa njom kao tekućom).
     */
    private void scheduleEpgChange() {
        if (epgTimer != null) epgTimer.cancel();
        long now = clock.nowUtcMs();
        long t = epg.nextChangeUtcMs(now);
        if (t < 0) return;
        epgTimer = mw.schedule(() -> {
            for (IptvListener l : listeners) l.epgChanged();
            scheduleEpgChange();
            if (epgReload != null) epgReload.cancel();
            epgReload = mw.schedule(() -> {
                if (state == State.READY || state == State.OPERATION_PENDING) refreshEpgInternal(nextRequestId++);
            }, EPG_RELOAD_AFTER_CHANGE_MS);
        }, Math.max(100, t - now + 50));
    }

    // ================================================================== izbor servisa (A04, A07, A09)

    /** Podrazumevani servis: najmanji broj (FR-006.02); poziva se ako TIF ne zada kanal. */
    public Ack tuneDefault() {
        return mw.call(() -> tuneTo(services.first()));
    }

    public Ack tune(String serviceId) {
        return mw.call(() -> tuneTo(services.byId(serviceId)));
    }

    /** FR-010.04 / FR-042: nevažeći broj se odbija uz obaveštenje, aktivni servis ostaje. */
    public Ack tuneNumber(int number) {
        return mw.call(() -> {
            Service s = services.byNumber(number);
            if (s == null && (state == State.READY || state == State.OPERATION_PENDING)) {
                showNotice(Notice.INVALID_NUMBER);
                return Ack.rejected(ErrorCode.INVALID_SERVICE);
            }
            return tuneTo(s);
        });
    }

    /** Sledeći (+1) / prethodni (−1) kružno, od poslednjeg traženog servisa (FR-008, FR-009, FR-046.02). */
    public Ack zap(int direction) {
        return mw.call(() -> tuneTo(services.adjacent(session.lastRequestedService(), direction)));
    }

    private Ack tuneTo(Service target) {
        if (state != State.READY && state != State.OPERATION_PENDING) return Ack.rejected(ErrorCode.INVALID_STATE);
        if (target == null) return Ack.rejected(ErrorCode.INVALID_SERVICE);
        long id = nextRequestId++;
        Service active = session.activeService();
        boolean sameAndStable = active != null && active.id.equals(target.id) && !session.isTuning()
                && pendingCmd == null;
        if (sameAndStable) { // P2: već aktivan servis – bez novog povezivanja
            notifyFinished(id, Command.TUNE, Outcome.SUCCESS, null);
            return Ack.accepted(id);
        }
        setPending(id, Command.TUNE);
        session.tune(target, (ok, err) -> complete(id, Command.TUNE, ok, err));
        publishStatus();
        return Ack.accepted(id);
    }

    // ================================================================== lokalna reprodukcija (SC-03)

    public Ack pause() {
        return mw.call(() -> {
            Ack busy = rejectWhileBusy(true);
            if (busy != null) return busy;
            if (!playback.canPause()) return Ack.rejected(ErrorCode.INVALID_STATE); // FR-024.01
            long id = nextRequestId++;
            setPending(id, Command.PAUSE);
            playback.pause((ok, err) -> mw.schedule(() -> complete(id, Command.PAUSE, ok,
                    ok ? null : ErrorCode.MEDIA_ERROR), 0));
            return Ack.accepted(id);
        });
    }

    public Ack resume() {
        return mw.call(() -> {
            Ack busy = rejectWhileBusy(false);
            if (busy != null) return busy;
            if (!playback.canResume()) return Ack.rejected(ErrorCode.INVALID_STATE); // FR-025.01
            long id = nextRequestId++;
            setPending(id, Command.RESUME);
            playback.resume((ok, err) -> mw.schedule(() -> complete(id, Command.RESUME, ok,
                    ok ? null : ErrorCode.BUFFER_EXPIRED), 0));
            return Ack.accepted(id);
        });
    }

    public Ack goLive() {
        return mw.call(() -> {
            Ack busy = rejectWhileBusy(false);
            if (busy != null) return busy;
            if (!playback.canGoLive()) return Ack.rejected(ErrorCode.INVALID_STATE); // FR-027.01
            if (session.signalLost()) { // t. 18
                showNotice(Notice.SIGNAL_UNAVAILABLE);
                return Ack.rejected(ErrorCode.NOT_AVAILABLE);
            }
            long id = nextRequestId++;
            setPending(id, Command.GO_LIVE);
            playback.goLive((ok, err) -> mw.schedule(() -> complete(id, Command.GO_LIVE, ok,
                    ok ? null : ErrorCode.MEDIA_ERROR), 0));
            return Ack.accepted(id);
        });
    }

    /**
     * Ručni izbor kvaliteta samo u LIVE režimu bez konfliktne operacije (FR-031.02, FR-033); isti kvalitet ne
     * menja reprodukciju (FR-031.06). Neuspeh čuva prethodni kvalitet i bafer (FR-037).
     */
    public Ack setQuality(Quality q) {
        return mw.call(() -> {
            Ack busy = rejectWhileBusy(true);
            if (busy != null) return busy;
            if (q == null) return Ack.rejected(ErrorCode.INVALID_STATE);
            if (playback.mode() != PlaybackMode.LIVE) { // FR-033.01/02
                showNotice(Notice.QUALITY_ONLY_IN_LIVE);
                return Ack.rejected(ErrorCode.INVALID_STATE);
            }
            if (session.signalLost()) {
                showNotice(Notice.SIGNAL_UNAVAILABLE);
                return Ack.rejected(ErrorCode.NOT_AVAILABLE);
            }
            long id = nextRequestId++;
            if (q == session.globalQuality()) {
                notifyFinished(id, Command.SET_QUALITY, Outcome.SUCCESS, null);
                return Ack.accepted(id);
            }
            setPending(id, Command.SET_QUALITY);
            session.switchQuality(q, (ok, err) -> complete(id, Command.SET_QUALITY, ok, err));
            publishStatus();
            return Ack.accepted(id);
        });
    }

    /**
     * Zajednička provera konflikta (A09): tokom promene servisa Pause/Resume/Go LIVE/kvalitet se odbijaju (P3,
     * FR-046.05/06); dok traje druga lokalna operacija ili promena kvaliteta – BUSY (FR-033.03/04).
     */
    private Ack rejectWhileBusy(boolean exclusiveWithQuality) {
        if (state != State.READY && state != State.OPERATION_PENDING) return Ack.rejected(ErrorCode.INVALID_STATE);
        if (session.isTuning() || pendingCmd == Command.TUNE) {
            showNotice(Notice.WAIT_FOR_CHANNEL_CHANGE);
            return Ack.rejected(ErrorCode.BUSY);
        }
        if (pendingCmd != null) return Ack.rejected(ErrorCode.BUSY);
        if (session.activeService() == null) return Ack.rejected(ErrorCode.INVALID_STATE);
        return null;
    }

    // ================================================================== zvuk (HLR-014–019)

    public Ack volumeStep(int direction) {
        return mw.call(() -> {
            playback.setVolume(playback.volume() + (direction > 0 ? cfg.volumeStep : -cfg.volumeStep));
            return volumeDone();
        });
    }

    public Ack setVolume(int level) {
        return mw.call(() -> {
            playback.setVolume(level);
            return volumeDone();
        });
    }

    public Ack setMuted(boolean muted) {
        return mw.call(() -> {
            playback.setMuted(muted);
            return volumeDone();
        });
    }

    public Ack toggleMute() {
        return mw.call(() -> {
            playback.setMuted(!playback.muted());
            return volumeDone();
        });
    }

    private Ack volumeDone() {
        if (state == State.CLOSED || state == State.RELEASING) return Ack.rejected(ErrorCode.INVALID_STATE);
        long id = nextRequestId++;
        notifyFinished(id, Command.VOLUME, Outcome.SUCCESS, null);
        publishStatus(); // FR-016.01, FR-019.01
        return Ack.accepted(id);
    }

    // ================================================================== zajednička mehanika

    private void setPending(long id, Command cmd) {
        pendingId = id;
        pendingCmd = cmd;
        state = State.OPERATION_PENDING;
    }

    /** A05/A08: završetak zahteva; slot se oslobađa samo ako je ovo aktuelni zahtev. */
    private void complete(long id, Command cmd, boolean ok, ErrorCode err) {
        Outcome o = ok ? Outcome.SUCCESS : (err == ErrorCode.CANCELLED ? Outcome.CANCELLED : Outcome.FAILED);
        if (pendingId == id) {
            pendingId = -1;
            pendingCmd = null;
            if (state == State.OPERATION_PENDING) state = State.READY;
        }
        notifyFinished(id, cmd, o, ok ? null : err);
        publishStatus();
    }

    /** Završni događaj se uvek šalje posle Ack-a (kroz red niti middleware-a), tačno jednom po zahtevu. */
    private void notifyFinished(long id, Command cmd, Outcome o, ErrorCode err) {
        diag.i(TAG, "#" + id + " " + cmd + " → " + o + (err != null ? " (" + err + ")" : ""));
        mw.schedule(() -> {
            for (IptvListener l : listeners) l.operationFinished(id, cmd, o, err);
        }, 0);
    }

    private void showNotice(Notice n) {
        if (n.persistent) {
            if (!activeNotices.add(n)) return;
        }
        diag.i(TAG, "obaveštenje: " + n.text);
        for (IptvListener l : listeners) l.notice(n, true);
    }

    private void clearNotice(Notice n) {
        if (activeNotices.remove(n)) {
            for (IptvListener l : listeners) l.notice(n, false);
        }
    }

    private void onTick() {
        playback.tick(); // P07, FR-029.02
        publishStatus();
        publishStreamInfo();
    }

    private void publishStatus() {
        Service s = session.activeService();
        PlaybackStatus st = new PlaybackStatus(s != null ? s.id : null, session.sessionId(), session.activeRouteId(),
                playback.mode(), playback.lagMs(), playback.atLive(), playback.playingQuality(),
                session.globalQuality(), session.pendingQuality(), session.isTuning(), playback.volume(),
                playback.muted(), playback.isVideoAvailable(), session.signalLost(), buffer.window().availableMs());
        status = st;
        for (IptvListener l : listeners) l.statusChanged(st);
    }

    private void publishStreamInfo() {
        StreamInfo si = streamInfo.snapshot();
        streamInfoSnapshot = si;
        for (IptvListener l : listeners) l.streamInfoChanged(si);
    }
}
