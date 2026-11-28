package m11.core.session;

import m11.core.buffer.TimeshiftBuffer;
import m11.core.model.ErrorCode;
import m11.core.model.M11Config;
import m11.core.model.Notice;
import m11.core.model.Quality;
import m11.core.model.Service;
import m11.core.platform.Clock;
import m11.core.platform.Diag;
import m11.core.platform.Scheduler;
import m11.core.playback.PlaybackController;
import m11.core.rtp.RtpReceiver;
import m11.core.rtsp.RtspClient;
import m11.core.stream.StreamInfoTracker;

import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/**
 * MW-05 Session Manager – SC-02 Session Management. Vlasnik medijske rute: promena servisa (zapping), globalni
 * kvalitet, promena kvaliteta (make-before-break), gubitak i obnova prijema, oslobađanje resursa.
 *
 * <p>Sve metode se pozivaju iz niti middleware-a ({@code mw}); blokirajuće otvaranje RTSP sesije ide na {@code io},
 * a rezultat se vraća u nit middleware-a. Zastareli rezultati (raniji zahtev ili ruta) se odbacuju (FR-046.04).
 */
public final class SessionManager {
    public enum State { NO_SESSION, TUNING, ACTIVE, SWITCHING_QUALITY, RECOVERING, ERROR, CLOSING }

    /** Završni ishod operacije rute (tune ili promena kvaliteta). */
    public interface Done {
        void finished(boolean success, ErrorCode error);
    }

    /** Pravljenje rute za servis i kvalitet; zamenljivo u testovima. */
    public interface RouteFactory {
        MediaRoute create(long routeId, Service service, Quality quality);
    }

    private static final String TAG = "SESSION";
    private final M11Config cfg;
    private final Scheduler mw;
    private final ExecutorService io;
    private final Clock clock;
    private final Diag diag;
    private final TimeshiftBuffer buffer;
    private final PlaybackController playback;
    private final StreamInfoTracker streamInfo;
    private final RouteFactory routes;
    private Consumer<Notice> notices = n -> { };
    private Consumer<Notice> clearNotices = n -> { };
    private Runnable changed = () -> { };

    private State state = State.NO_SESSION;
    private long nextRouteId = 1;
    private long sessionId = 0;
    private Service activeService;
    private MediaRoute activeRoute;
    private Quality globalQuality;
    private Scheduler.Cancellable watchdog;

    // Tune u toku (M01/M04/M12)
    private long tuneToken = 0;
    private Service tuneTarget;
    private Done tuneDone;
    private MediaRoute tuneRoute;
    private Scheduler.Cancellable tuneDeadline, tunePoll;

    // Promena kvaliteta u toku (M05–M08)
    private MediaRoute candidate;
    private Quality candidateQuality;
    private Done qualityDone;
    private Scheduler.Cancellable qualityDeadline, qualityPoll;
    private boolean commitRequested;

    // Oporavak (M09–M11)
    private long recoveringSinceMs;
    private Scheduler.Cancellable retryTimer;
    private MediaRoute retryRoute;
    private boolean signalLost;

    public SessionManager(M11Config cfg, Scheduler mw, ExecutorService io, Clock clock, Diag diag, TimeshiftBuffer buffer,
                          PlaybackController playback, StreamInfoTracker streamInfo, RouteFactory routes) {
        this.cfg = cfg;
        this.mw = mw;
        this.io = io;
        this.clock = clock;
        this.diag = diag;
        this.buffer = buffer;
        this.playback = playback;
        this.streamInfo = streamInfo;
        this.routes = routes;
        this.globalQuality = cfg.defaultQuality;
        buffer.setListener((routeId, q, off) -> mw.schedule(() -> onQualityBoundary(routeId, q), 0));
    }

    public void setNoticeSinks(Consumer<Notice> show, Consumer<Notice> clear) {
        this.notices = show;
        this.clearNotices = clear;
    }

    /** Poziva se pri svakoj promeni stanja koju treba objaviti (statusChanged). */
    public void setChangeListener(Runnable r) {
        this.changed = r;
    }

    public State state() {
        return state;
    }

    public Service activeService() {
        return activeService;
    }

    /** Servis koji je poslednji tražen (aktivan ili u toku) – osnova za zapping (FR-046.02). */
    public Service lastRequestedService() {
        return tuneTarget != null ? tuneTarget : activeService;
    }

    public Quality globalQuality() {
        return globalQuality;
    }

    public Quality pendingQuality() {
        return state == State.SWITCHING_QUALITY ? candidateQuality : null;
    }

    public boolean isTuning() {
        return state == State.TUNING;
    }

    public boolean signalLost() {
        return signalLost;
    }

    public long sessionId() {
        return sessionId;
    }

    public long activeRouteId() {
        return activeRoute != null ? activeRoute.routeId : -1;
    }

    public RtpReceiver activeReceiver() {
        return activeRoute != null ? activeRoute.receiver() : null;
    }

    private RtspClient.Transport transport() {
        return cfg.rtpOverTcp ? RtspClient.Transport.TCP_INTERLEAVED : RtspClient.Transport.UDP;
    }

    // ================================================================== Zapping (M01–M04, M12)

    /**
     * Promena servisa sa globalnim kvalitetom (FR-036.01). Ima prioritet nad promenom kvaliteta (FR-046.01):
     * aktivna promena kvaliteta se otkazuje. Noviji tune zamenjuje stariji (M12); prethodni dobija ishod CANCELLED.
     * Stari servis radi dok nova RTSP sesija ne krene (t. 17); neuspeh ga ostavlja aktivnim (M03).
     */
    public void tune(Service target, Done done) {
        cancelQualitySwitch(ErrorCode.CANCELLED);
        cancelTune(ErrorCode.CANCELLED);
        stopRecovery();
        long token = ++tuneToken;
        tuneTarget = target;
        tuneDone = done;
        Quality q = globalQuality;
        MediaRoute route = routes.create(nextRouteId++, target, q);
        tuneRoute = route;
        state = State.TUNING;
        diag.i(TAG, "TUNING → " + target + " u " + q + " (ruta " + route.routeId + ")");
        changed.run();
        tuneDeadline = mw.schedule(() -> onTuneTimeout(token), cfg.tuneTimeoutMs);
        io.execute(() -> {
            try {
                route.prepare(transport()); // DESCRIBE + SETUP: lokator proveren, stari servis još radi
                mw.schedule(() -> onTunePrepared(token, route), 0);
            } catch (Exception e) {
                mw.schedule(() -> onTuneFailed(token, route, e.getMessage()), 0);
            }
        });
    }

    private void onTunePrepared(long token, MediaRoute route) {
        if (token != tuneToken || state != State.TUNING) { // zastareo (M12) – zatvori bez uticaja
            io.execute(route::close);
            return;
        }
        // Nova sesija: stari servis se završava (FR-007.08), bafer se prazni (FR-030.01/02).
        MediaRoute old = activeRoute;
        stopWatchdog();
        playback.deactivate();
        sessionId++;
        buffer.reset(sessionId, route.routeId, route.quality);
        activeRoute = route;
        activeService = tuneTarget;
        attachRoute(route);
        streamInfo.newRoute(route, tuneTarget, route.quality);
        if (old != null) io.execute(old::close);
        io.execute(() -> {
            try {
                route.start(); // PLAY tek kada su bafer i parser povezani
            } catch (Exception e) {
                mw.schedule(() -> {
                    if (token != tuneToken || state != State.TUNING) return;
                    finishTune(false, ErrorCode.NOT_AVAILABLE);
                    enterRecovering("PLAY nije uspeo: " + e.getMessage());
                }, 0);
            }
        });
        diag.i(TAG, "RTSP sesija za " + activeService + " pokrenuta; čeka se reproduktivna pozicija");
        tunePoll = mw.scheduleRepeating(() -> pollTuneReady(token), 100);
        changed.run();
    }

    private void pollTuneReady(long token) {
        if (token != tuneToken || state != State.TUNING) {
            cancel(tunePoll);
            return;
        }
        if (playback.state() != PlaybackController.State.INACTIVE) return; // priprema je već pokrenuta
        boolean started = playback.startLive((ok, err) -> mw.schedule(() -> onTunePlaybackReady(token, ok, err), 0));
        if (started) cancel(tunePoll);
    }

    /** M02: ruta spremna i prvi kadar prikazan – potvrda nove sesije i LIVE režima (FR-030.03). */
    private void onTunePlaybackReady(long token, boolean ok, String err) {
        if (token != tuneToken || state != State.TUNING) return;
        if (!ok) {
            finishTune(false, ErrorCode.MEDIA_ERROR);
            enterRecovering("reprodukcija nije uspela: " + err);
            return;
        }
        state = State.ACTIVE;
        diag.i(TAG, "ACTIVE: " + activeService + " (sesija " + sessionId + ", ruta " + activeRoute.routeId + ")");
        finishTune(true, null);
        changed.run();
    }

    private void onTuneFailed(long token, MediaRoute route, String reason) {
        if (token != tuneToken || state != State.TUNING) return;
        diag.w(TAG, "tune nije uspeo: " + reason);
        io.execute(route::close);
        tuneRoute = null;
        // M03: stari servis ostaje aktivan ako ruta postoji (t. 17), inače ERROR.
        state = activeRoute != null && !activeRoute.isClosed() ? State.ACTIVE : State.ERROR;
        if (signalLost && activeRoute != null) state = State.RECOVERING;
        notices.accept(Notice.CHANNEL_UNAVAILABLE);
        finishTune(false, ErrorCode.NOT_AVAILABLE);
        if (state == State.RECOVERING) scheduleRetry();
        changed.run();
    }

    private void onTuneTimeout(long token) {
        if (token != tuneToken || state != State.TUNING) return;
        diag.w(TAG, "istekao rok za promenu servisa");
        if (activeService == tuneTarget && activeRoute == tuneRoute) {
            // RTSP sesija je krenula, ali slika nije stigla: servis je promenjen, prelazi se u oporavak.
            finishTune(false, ErrorCode.TIMEOUT);
            enterRecovering("nema slike u roku");
        } else {
            MediaRoute r = tuneRoute;
            if (r != null) io.execute(r::close);
            tuneRoute = null;
            state = activeRoute != null ? State.ACTIVE : State.ERROR;
            notices.accept(Notice.CHANNEL_UNAVAILABLE);
            finishTune(false, ErrorCode.TIMEOUT);
        }
        changed.run();
    }

    private void finishTune(boolean ok, ErrorCode err) {
        cancel(tuneDeadline);
        cancel(tunePoll);
        Done d = tuneDone;
        tuneDone = null;
        tuneTarget = null;
        tuneRoute = null;
        if (d != null) d.finished(ok, err);
    }

    private void cancelTune(ErrorCode reason) {
        if (state != State.TUNING) return;
        MediaRoute r = tuneRoute;
        if (r != null && r != activeRoute) io.execute(r::close);
        tuneToken++;
        Done d = tuneDone;
        tuneDone = null;
        cancel(tuneDeadline);
        cancel(tunePoll);
        tuneTarget = null;
        tuneRoute = null;
        state = activeRoute != null ? State.ACTIVE : State.NO_SESSION;
        if (d != null) d.finished(false, reason);
    }

    // ================================================================== Promena kvaliteta (M05–M08)

    /**
     * M05: kandidat drugog kvaliteta istog servisa; postojeći bafer i kvalitet ostaju do potvrde (D15, D16).
     * Dozvoljenost (samo LIVE, bez konflikta) proverava API (FR-031.02, FR-033).
     */
    public void switchQuality(Quality q, Done done) {
        if (state != State.ACTIVE || activeService == null) {
            done.finished(false, ErrorCode.INVALID_STATE);
            return;
        }
        if (q == globalQuality) { // FR-031.06 (P2): bez promene
            done.finished(true, null);
            return;
        }
        MediaRoute cand = routes.create(nextRouteId++, activeService, q);
        candidate = cand;
        candidateQuality = q;
        qualityDone = done;
        commitRequested = false;
        state = State.SWITCHING_QUALITY;
        buffer.beginCandidate(cand.routeId, q);
        cand.addSink(buffer);
        diag.i(TAG, "SWITCHING_QUALITY → " + q + " (kandidat ruta " + cand.routeId + ")");
        changed.run();
        final MediaRoute c = cand;
        qualityDeadline = mw.schedule(() -> onQualityTimeout(c), cfg.qualityTimeoutMs);
        io.execute(() -> {
            try {
                c.open(transport());
                mw.schedule(() -> onCandidateOpened(c), 0);
            } catch (Exception e) {
                mw.schedule(() -> failQualitySwitch(c, "RTSP: " + e.getMessage()), 0);
            }
        });
    }

    private void onCandidateOpened(MediaRoute c) {
        if (c != candidate) {
            io.execute(c::close);
            return;
        }
        qualityPoll = mw.scheduleRepeating(() -> {
            if (c != candidate) {
                cancel(qualityPoll);
                return;
            }
            if (!commitRequested && buffer.candidateReady()) { // FR-031.04: spreman tok
                commitRequested = buffer.requestCommit();
                if (commitRequested && (signalLost || activeRoute == null || activeRoute.receiver().isLost())) {
                    buffer.commitCandidateNow(); // stara isporuka ne radi (M08)
                }
            }
        }, 50);
    }

    /** M06: granica G upisana – nova ruta je aktivna, globalni kvalitet potvrđen, stara ruta se zatvara. */
    private void onQualityBoundary(long routeId, Quality q) {
        if (candidate == null || candidate.routeId != routeId) return;
        MediaRoute old = activeRoute;
        MediaRoute c = candidate;
        stopWatchdog();
        activeRoute = c;
        attachRoute(c);
        streamInfo.newRoute(c, activeService, q); // FR-040.04/05
        globalQuality = q; // FR-031.05, FR-035.02
        candidate = null;
        candidateQuality = null;
        cancel(qualityDeadline);
        cancel(qualityPoll);
        state = State.ACTIVE;
        if (signalLost) {
            signalLost = false;
            stopRecovery();
            clearNotices.accept(Notice.NO_SIGNAL);
        }
        if (old != null && old != c) io.execute(old::close);
        diag.i(TAG, "kvalitet potvrđen: " + q + " (ruta " + c.routeId + ")");
        Done d = qualityDone;
        qualityDone = null;
        if (d != null) d.finished(true, null);
        changed.run();
    }

    private void onQualityTimeout(MediaRoute c) {
        if (c != candidate) return;
        if (buffer.candidateReady() && buffer.commitCandidateNow()) return; // granica stiže kao događaj
        failQualitySwitch(c, "istekao rok od " + cfg.qualityTimeoutMs + " ms");
    }

    /** M07: kandidat se odbacuje; prethodni kvalitet i bafer ostaju (FR-037.01–04). */
    private void failQualitySwitch(MediaRoute c, String reason) {
        if (c != candidate) return;
        diag.w(TAG, "promena kvaliteta nije uspela: " + reason);
        buffer.abortCandidate();
        io.execute(c::close);
        candidate = null;
        candidateQuality = null;
        cancel(qualityDeadline);
        cancel(qualityPoll);
        state = signalLost ? State.RECOVERING : State.ACTIVE; // M07 / M08
        notices.accept(Notice.QUALITY_CHANGE_FAILED);
        Done d = qualityDone;
        qualityDone = null;
        if (d != null) d.finished(false, ErrorCode.MEDIA_ERROR);
        changed.run();
    }

    private void cancelQualitySwitch(ErrorCode reason) {
        if (candidate == null) return;
        buffer.abortCandidate();
        MediaRoute c = candidate;
        io.execute(c::close);
        candidate = null;
        candidateQuality = null;
        cancel(qualityDeadline);
        cancel(qualityPoll);
        if (state == State.SWITCHING_QUALITY) state = signalLost ? State.RECOVERING : State.ACTIVE;
        Done d = qualityDone;
        qualityDone = null;
        if (d != null) d.finished(false, reason);
    }

    // ================================================================== Prijem, gubitak i oporavak (M09–M11)

    private void attachRoute(MediaRoute r) {
        r.receiver().setListener(new RtpReceiver.Listener() {
            @Override
            public void onReceiveLost(long routeId) {
                mw.schedule(() -> SessionManager.this.onReceiveLost(routeId), 0);
            }

            @Override
            public void onReceiveRestored(long routeId) {
                mw.schedule(() -> SessionManager.this.onReceiveRestored(routeId), 0);
            }
        });
        r.rtsp().setConnectionListener(reason -> mw.schedule(() -> onReceiveLost(r.routeId), 0));
        if (!r.hasSink(buffer)) r.addSink(buffer);
        watchdog = mw.scheduleRepeating(r.receiver()::checkTimeout, 250);
    }

    private void stopWatchdog() {
        cancel(watchdog);
        watchdog = null;
    }

    /** M09: prekid prijema – obaveštenje i automatski reconnect; bafer se ne briše (FR-044.01, FR-045.01). */
    private void onReceiveLost(long routeId) {
        if (activeRoute == null || routeId != activeRoute.routeId) return;
        if (signalLost) { // i obnovljena ruta je ostala bez podataka: sledeći pokušaj
            if (retryRoute == null) scheduleRetry();
            return;
        }
        if (state == State.SWITCHING_QUALITY && buffer.candidateReady()) {
            buffer.commitCandidateNow(); // M08: prelazak na kandidata koji radi
            return;
        }
        enterRecovering("prekid prijema na ruti " + routeId);
    }

    private void enterRecovering(String reason) {
        diag.w(TAG, "RECOVERING: " + reason);
        signalLost = true;
        if (state != State.SWITCHING_QUALITY) state = State.RECOVERING;
        recoveringSinceMs = clock.monotonicMs();
        notices.accept(Notice.NO_SIGNAL);
        scheduleRetry();
        changed.run();
    }

    /** Ista ruta ponovo isporučuje pakete (M10). */
    private void onReceiveRestored(long routeId) {
        if (activeRoute == null || routeId != activeRoute.routeId || !signalLost) return;
        recovered();
    }

    private void recovered() {
        signalLost = false;
        stopRecovery();
        if (state == State.RECOVERING) state = State.ACTIVE;
        clearNotices.accept(Notice.NO_SIGNAL); // FR-044.02
        diag.i(TAG, "prijem obnovljen → " + state);
        changed.run();
    }

    /** Politika pokušaja (t. 18): svakih 2 s tokom prvih 30 s, zatim svakih 10 s, dok je aplikacija otvorena. */
    private void scheduleRetry() {
        cancel(retryTimer);
        long since = clock.monotonicMs() - recoveringSinceMs;
        long delay = since < cfg.retryFastWindowMs ? cfg.retryFastMs : cfg.retrySlowMs;
        retryTimer = mw.schedule(this::retry, delay);
    }

    private void retry() {
        if (!signalLost || activeService == null || retryRoute != null || state == State.TUNING) return;
        Service s = activeService;
        Quality q = globalQuality;
        MediaRoute r = routes.create(nextRouteId++, s, q);
        retryRoute = r;
        diag.i(TAG, "ponovno povezivanje: " + s + " " + q + " (ruta " + r.routeId + ")");
        io.execute(() -> {
            try {
                r.prepare(transport());
                mw.schedule(() -> onRetryOpened(r), 0);
            } catch (Exception e) {
                mw.schedule(() -> {
                    if (retryRoute != r) return;
                    retryRoute = null;
                    io.execute(r::close);
                    diag.w(TAG, "pokušaj nije uspeo: " + e.getMessage());
                    if (signalLost) scheduleRetry();
                }, 0);
            }
        });
    }

    private void onRetryOpened(MediaRoute r) {
        if (retryRoute != r || !signalLost || activeService == null || !activeService.id.equals(r.serviceId)) {
            if (retryRoute == r) retryRoute = null;
            io.execute(r::close);
            return;
        }
        retryRoute = null;
        MediaRoute old = activeRoute;
        stopWatchdog();
        buffer.continueWithRoute(r.routeId, r.quality); // isti servis: bafer se čuva, granica na nastavku
        activeRoute = r;
        attachRoute(r);
        streamInfo.newRoute(r, activeService, r.quality);
        if (old != null) io.execute(old::close);
        io.execute(() -> {
            try {
                r.start();
            } catch (Exception e) {
                mw.schedule(() -> onReceiveLost(r.routeId), 0);
            }
        });
        // Obnova se potvrđuje tek kada nova ruta stvarno isporučuje podatke (FR-045.02).
        final Scheduler.Cancellable[] poll = new Scheduler.Cancellable[1];
        poll[0] = mw.scheduleRepeating(() -> {
            if (activeRoute != r || !signalLost) {
                cancel(poll[0]);
                return;
            }
            if (r.receiver().stats().tsPackets > 0) {
                cancel(poll[0]);
                recovered();
                PlaybackController.State ps = playback.state();
                if (ps == PlaybackController.State.INACTIVE || ps == PlaybackController.State.STALLED) {
                    tunePoll = mw.scheduleRepeating(() -> {
                        if (playback.state() != PlaybackController.State.INACTIVE
                                && playback.state() != PlaybackController.State.STALLED) {
                            cancel(tunePoll);
                        } else if (playback.startLive((ok, err) -> { })) {
                            cancel(tunePoll);
                        }
                    }, 100);
                }
            }
        }, 100);
    }

    private void stopRecovery() {
        cancel(retryTimer);
        retryTimer = null;
        if (retryRoute != null) {
            MediaRoute r = retryRoute;
            retryRoute = null;
            io.execute(r::close);
        }
    }

    // ================================================================== Kraj (M13/M14)

    public void release() {
        state = State.CLOSING;
        cancelQualitySwitch(ErrorCode.CANCELLED);
        cancelTune(ErrorCode.CANCELLED);
        stopRecovery();
        stopWatchdog();
        playback.deactivate();
        if (activeRoute != null) {
            MediaRoute r = activeRoute;
            io.execute(r::close);
        }
        activeRoute = null;
        activeService = null;
        signalLost = false;
        state = State.NO_SESSION;
        diag.i(TAG, "sesija oslobođena");
    }

    private static void cancel(Scheduler.Cancellable c) {
        if (c != null) c.cancel();
    }
}
