#include "NativeIptv.h"

#include <algorithm>

namespace m11 {

namespace {
constexpr const char *kApi = "API";
constexpr const char *kSession = "SESSION";
constexpr const char *kPlay = "PLAY";

const char *commandName(Command c) {
    switch (c) {
        case Command::Initialize: return "INITIALIZE";
        case Command::RefreshServices: return "REFRESH_SERVICES";
        case Command::RefreshEpg: return "REFRESH_EPG";
        case Command::Tune: return "TUNE";
        case Command::Pause: return "PAUSE";
        case Command::Resume: return "RESUME";
        case Command::GoLive: return "GO_LIVE";
        case Command::SetQuality: return "SET_QUALITY";
        case Command::Volume: return "VOLUME";
        default: return "RELEASE";
    }
}

const char *outcomeName(Outcome o) {
    return o == Outcome::Success ? "SUCCESS" : o == Outcome::Failed ? "FAILED" : "CANCELLED";
}

const char *errorName(ErrorCode e) {
    static const char *names[] = {"INVALID_SERVICE", "INVALID_STATE", "BUSY", "NETWORK_ERROR", "TIMEOUT",
                                  "MEDIA_ERROR", "BUFFER_EXPIRED", "NOT_AVAILABLE", "CANCELLED"};
    return names[int(e)];
}

std::string describe(const Service &s) { return std::to_string(s.number) + " " + s.name + " (" + s.id + ")"; }
} // namespace

NativeIptv::NativeIptv(NativeConfig cfg, ApiListener &listener, NativePlayer &player, Diag &diag, const Clock &clock,
                       EventLoop::Task loopStart, EventLoop::Task loopStop)
        : cfg_(std::move(cfg)), listener_(listener), player_(player), diag_(diag), clock_(clock),
          buffer_(cfg_.bufferCapacityMs, cfg_.bufferMaxBytes, diag), rest_(cfg_.restBaseUrl, cfg_.restTimeoutMs, diag),
          streamInfo_(loop_, diag, buffer_, cfg_.psiTimeoutMs),
          volume_(cfg_.initialVolume), loop_("m11-native-mw", std::move(loopStart), std::move(loopStop)) {
    // Granica kvaliteta se upisuje u niti prijema; odluka se donosi u niti petlje.
    streamInfo_.setChangeListener([this] { publishStreamInfo(); });
    buffer_.setListener([this](int64_t routeId, Quality q, int64_t) {
        loop_.post([this, routeId, q] { onQualityBoundary(routeId, q); });
    });
    diag_.i(kApi, "nativni middleware spreman; REST " + cfg_.restBaseUrl);
}

NativeIptv::~NativeIptv() {
    if (state_ != ApiState::Closed) release();
    loop_.shutdown();
    io_.shutdown(); // zatvaranja ruta (TEARDOWN) se izvrše, niti se čekaju
    closeAllRoutesNow(); // pre uništenja petlje: povratni pozivi ruta više ne stižu (NFR-N04)
    buffer_.setListener(nullptr);
}

void NativeIptv::closeAllRoutesNow() {
    for (std::shared_ptr<MediaRoute> *r : {&candidate_, &retryRoute_, &tuneRoute_, &activeRoute_}) {
        if (*r) (*r)->close();
        r->reset();
    }
}

// ------------------------------------------------------------------ upiti

std::string NativeIptv::adjacentServiceId(const std::string &fromServiceId, int direction) {
    return loop_.call([&]() -> std::string {
        const Service *from = nullptr;
        if (!fromServiceId.empty()) from = catalog_.byId(fromServiceId);
        else if (tuneTarget_) from = &*tuneTarget_;
        else if (activeService_) from = &*activeService_;
        const Service *s = catalog_.adjacent(from, direction);
        return s ? s->id : std::string();
    });
}

std::string NativeIptv::serviceIdByNumber(int number) {
    return loop_.call([&]() -> std::string {
        const Service *s = catalog_.byNumber(number);
        return s ? s->id : std::string();
    });
}

// ------------------------------------------------------------------ katalog (A01–A03)

Ack NativeIptv::initialize() {
    return loop_.call([&]() -> Ack {
        if (state_ != ApiState::New) return Ack::rejected(ErrorCode::InvalidState);
        int64_t id = nextRequestId_++;
        state_ = ApiState::Initializing;
        loadCatalog(id, true);
        if (tick_ == 0) {
            tick_ = loop_.scheduleRepeating([this] {
                tickPlayback(); // P07, FR-029.02
                publishStatus();
                publishStreamInfo();
            }, cfg_.statusTickMs);
        }
        return Ack::accepted(id);
    });
}

void NativeIptv::loadCatalog(int64_t id, bool initializing) {
    io_.execute([this, id, initializing] {
        try {
            std::vector<Service> list = rest_.fetchServices();
            loop_.post([this, id, initializing, list] { onCatalog(id, initializing, list, ""); });
        } catch (const std::exception &e) {
            std::string why = e.what();
            loop_.post([this, id, initializing, why] {
                onCatalog(id, initializing, {}, why.empty() ? "nepoznata greška" : why);
            });
        }
    });
}

void NativeIptv::onCatalog(int64_t id, bool initializing, std::vector<Service> list, const std::string &error) {
    Command cmd = initializing ? Command::Initialize : Command::RefreshServices;
    if (state_ == ApiState::Closed || state_ == ApiState::Releasing) return;
    if (error.empty()) {
        catalog_.replace(std::move(list)); // potpuna zamena (t. 12); aktivni servis se ne prekida
        clearNotice(Notice::RestUnavailable);
        if (initializing && state_ == ApiState::Initializing) state_ = ApiState::Ready;
        loop_.cancel(catalogRetry_);
        catalogRetry_ = 0;
        notifyFinished(id, cmd, Outcome::Success, std::nullopt);
        listener_.onServices(catalog_.services());
        refreshEpgInternal(nextRequestId_++);
    } else {
        diag_.w(kApi, "katalog nije dostupan: " + error);
        showNotice(Notice::RestUnavailable); // aktivna reprodukcija se nastavlja (FR-043.03)
        if (initializing && state_ == ApiState::Initializing) state_ = ApiState::New;
        notifyFinished(id, cmd, Outcome::Failed, ErrorCode::NetworkError);
        if (!catalog_.isLoaded()) {
            loop_.cancel(catalogRetry_);
            catalogRetry_ = loop_.schedule([this] {
                if (state_ == ApiState::New) initialize();
            }, cfg_.catalogRetryMs);
        }
    }
}

// ------------------------------------------------------------------ servisi i EPG (A10, SEQ-07)

Ack NativeIptv::refreshServices() {
    return loop_.call([&]() -> Ack {
        if (!accepting()) return Ack::rejected(ErrorCode::InvalidState);
        int64_t id = nextRequestId_++;
        loadCatalog(id, false);
        return Ack::accepted(id);
    });
}

Ack NativeIptv::refreshEpg() {
    return loop_.call([&]() -> Ack {
        if (!accepting()) return Ack::rejected(ErrorCode::InvalidState);
        int64_t id = nextRequestId_++;
        refreshEpgInternal(id);
        return Ack::accepted(id);
    });
}

Ack NativeIptv::ensureEpgFresh() {
    return loop_.call([&]() -> Ack {
        if (!epg_.needsRefresh(clock_.nowUtcMs(), cfg_.epgMaxAgeMs)) return Ack::rejected(ErrorCode::InvalidState);
        int64_t id = nextRequestId_++;
        refreshEpgInternal(id);
        return Ack::accepted(id);
    });
}

void NativeIptv::refreshEpgInternal(int64_t id) {
    int64_t now = clock_.nowUtcMs();
    int64_t from = now - 3'600'000, to = now + cfg_.epgHorizonMs;
    io_.execute([this, id, from, to] {
        try {
            std::vector<EpgEvent> events = rest_.fetchEpg(from, to);
            loop_.post([this, id, events] {
                if (state_ == ApiState::Closed || state_ == ApiState::Releasing) return;
                epg_.replace(events, clock_.nowUtcMs());
                clearNotice(Notice::EpgStale);
                notifyFinished(id, Command::RefreshEpg, Outcome::Success, std::nullopt);
                listener_.onEpgChanged();
                scheduleEpgChange();
            });
        } catch (const std::exception &e) {
            std::string why = e.what();
            loop_.post([this, id, why] {
                if (state_ == ApiState::Closed || state_ == ApiState::Releasing) return;
                diag_.w(kApi, "EPG nije dostupan: " + why);
                epg_.markStale(); // FR-043.02: postojeći podaci ostaju
                showNotice(epg_.hasData() ? Notice::EpgStale : Notice::RestUnavailable);
                notifyFinished(id, Command::RefreshEpg, Outcome::Failed, ErrorCode::NetworkError);
                listener_.onEpgChanged();
            });
        }
    });
}

/**
 * FR-022.03: vremenski događaj na kraju tekuće emisije → aplikacija ponovo traži now/next, a malo zatim se EPG
 * ponovo učitava (kanal emituje isti video u krug, pa server posle kraja emisije šalje novi raspored).
 */
void NativeIptv::scheduleEpgChange() {
    loop_.cancel(epgTimer_);
    epgTimer_ = 0;
    int64_t now = clock_.nowUtcMs();
    int64_t t = epg_.nextChangeUtcMs(now);
    if (t < 0) return;
    epgTimer_ = loop_.schedule([this] {
        listener_.onEpgChanged();
        scheduleEpgChange();
        loop_.cancel(epgReload_);
        epgReload_ = loop_.schedule([this] {
            epgReload_ = 0;
            if (state_ == ApiState::Ready || state_ == ApiState::OperationPending) refreshEpgInternal(nextRequestId_++);
        }, kEpgReloadAfterChangeMs);
    }, std::max<int64_t>(100, t - now + 50));
}

std::vector<EpgEvent> NativeIptv::getEpg(const std::string &serviceId, int64_t fromUtcMs, int64_t toUtcMs) {
    return loop_.call([&] { return epg_.events(serviceId, fromUtcMs, toUtcMs); });
}

NowNext NativeIptv::getNowNext(const std::string &serviceId) {
    return loop_.call([&] { return epg_.nowNext(serviceId, clock_.nowUtcMs()); });
}

bool NativeIptv::isEpgStale() {
    return loop_.call([&] { return epg_.isStale(); });
}

// ------------------------------------------------------------------ izbor servisa (zapping)

Ack NativeIptv::tune(const std::string &serviceId) {
    return loop_.call([&] { return tuneTo(catalog_.byId(serviceId)); });
}

Ack NativeIptv::tuneDefault() {
    return loop_.call([&] { return tuneTo(catalog_.first()); });
}

Ack NativeIptv::tuneNumber(int number) {
    return loop_.call([&]() -> Ack {
        const Service *s = catalog_.byNumber(number);
        if (s == nullptr && accepting()) {
            showNotice(Notice::InvalidNumber);
            return Ack::rejected(ErrorCode::InvalidService);
        }
        return tuneTo(s);
    });
}

Ack NativeIptv::zap(int direction) {
    return loop_.call([&] {
        const Service *from = tuneTarget_ ? &*tuneTarget_ : activeService_ ? &*activeService_ : nullptr;
        return tuneTo(catalog_.adjacent(from, direction));
    });
}

void NativeIptv::reportInvalidNumber() {
    loop_.post([this] { showNotice(Notice::InvalidNumber); });
}

/**
 * Promena servisa (FR-036.01): noviji zahtev zamenjuje stariji (prethodni dobija CANCELLED); stari servis radi dok
 * nova RTSP sesija ne krene (t. 17); neuspeh ga ostavlja aktivnim.
 */
Ack NativeIptv::tuneTo(const Service *target) {
    if (!accepting()) return Ack::rejected(ErrorCode::InvalidState);
    if (target == nullptr) return Ack::rejected(ErrorCode::InvalidService);
    int64_t id = nextRequestId_++;
    bool sameAndStable = activeService_ && activeService_->id == target->id && !tuneTarget_ && !pendingCmd_;
    if (sameAndStable) { // već aktivan servis – bez novog povezivanja
        notifyFinished(id, Command::Tune, Outcome::Success, std::nullopt);
        return Ack::accepted(id);
    }
    Service svc = *target;
    cancelQualitySwitch(ErrorCode::Cancelled); // promena servisa ima prioritet (FR-046.01)
    cancelTune(ErrorCode::Cancelled);
    stopRecovery();
    setPending(id, Command::Tune);
    int64_t token = ++tuneToken_;
    tuneTarget_ = svc;
    tuneRequestId_ = id;
    auto route = std::make_shared<MediaRoute>(nextRouteId_++, svc.id, globalQuality_, svc.locator(globalQuality_), clock_,
                                              diag_, cfg_.rtspTimeoutMs, cfg_.receiveLossTimeoutMs);
    tuneRoute_ = route;
    diag_.i(kSession, "TUNING → " + describe(svc) + " u " + qualityName(globalQuality_) + " (ruta "
            + std::to_string(route->routeId) + ")");
    tuneDeadline_ = loop_.schedule([this, token] { onTuneTimeout(token); }, cfg_.tuneTimeoutMs);
    io_.execute([this, token, route] {
        try {
            route->prepare(RtspClient::Transport::TcpInterleaved); // DESCRIBE + SETUP; stari servis još radi
            loop_.post([this, token, route] { onTunePrepared(token, route); });
        } catch (const std::exception &e) {
            std::string why = e.what();
            loop_.post([this, token, route, why] { onTuneFailed(token, route, why); });
        }
    });
    publishStatus();
    return Ack::accepted(id);
}

void NativeIptv::onTunePrepared(int64_t token, std::shared_ptr<MediaRoute> route) {
    if (token != tuneToken_ || !tuneTarget_) { // zastareo zahtev – zatvara se bez uticaja
        closeRoute(route);
        return;
    }
    // Nova sesija: stari servis se završava (FR-007.08), bafer se prazni (FR-030.01/02).
    std::shared_ptr<MediaRoute> old = activeRoute_;
    stopWatchdog();
    deactivatePlayback();
    sessionId_++;
    buffer_.reset(sessionId_, route->routeId, route->quality);
    activeRoute_ = route;
    activeService_ = *tuneTarget_;
    signalLost_ = false; // nova sesija; stari prekid se ne prenosi
    clearNotice(Notice::NoSignal);
    attachRoute(route);
    streamInfo_.newRoute(route, *activeService_, route->quality);
    if (old && old != route) closeRoute(old);
    io_.execute([this, token, route] {
        try {
            route->start(); // PLAY tek kad je bafer povezan
        } catch (const std::exception &e) {
            std::string why = e.what();
            loop_.post([this, token, why] {
                if (token != tuneToken_ || !tuneTarget_) return;
                finishTune(false, ErrorCode::NotAvailable);
                enterRecovering("PLAY nije uspeo: " + why);
            });
        }
    });
    diag_.i(kSession, "RTSP sesija za " + describe(*activeService_) + " pokrenuta; čeka se reproduktivna pozicija");
    tunePoll_ = loop_.scheduleRepeating([this, token] { pollTuneReady(token); }, 100);
    publishStatus();
}

void NativeIptv::pollTuneReady(int64_t token) {
    if (token != tuneToken_ || !tuneTarget_) {
        loop_.cancel(tunePoll_);
        tunePoll_ = 0;
        return;
    }
    if (play_ != Play::Inactive) return; // priprema je već pokrenuta
    if (startLive()) {
        loop_.cancel(tunePoll_);
        tunePoll_ = 0;
    }
}

void NativeIptv::onTuneFailed(int64_t token, std::shared_ptr<MediaRoute> route, const std::string &reason) {
    closeRoute(route);
    if (token != tuneToken_ || !tuneTarget_) return;
    diag_.w(kSession, "tune nije uspeo: " + reason);
    tuneRoute_.reset();
    showNotice(Notice::ChannelUnavailable); // stari servis ostaje aktivan ako postoji (M03)
    finishTune(false, ErrorCode::NotAvailable);
    if (signalLost_ && activeRoute_) scheduleRetry();
    publishStatus();
}

void NativeIptv::onTuneTimeout(int64_t token) {
    if (token != tuneToken_ || !tuneTarget_) return;
    diag_.w(kSession, "istekao rok za promenu servisa");
    if (activeRoute_ && activeRoute_ == tuneRoute_) {
        // RTSP sesija je krenula, ali slika nije stigla: servis je promenjen, prelazi se u oporavak.
        finishTune(false, ErrorCode::Timeout);
        enterRecovering("nema slike u roku");
        return;
    }
    if (tuneRoute_) closeRoute(tuneRoute_);
    showNotice(Notice::ChannelUnavailable);
    finishTune(false, ErrorCode::Timeout);
    publishStatus();
}

void NativeIptv::finishTune(bool ok, std::optional<ErrorCode> err) {
    loop_.cancel(tuneDeadline_);
    loop_.cancel(tunePoll_);
    tuneDeadline_ = tunePoll_ = 0;
    int64_t id = tuneRequestId_;
    tuneTarget_.reset();
    tuneRoute_.reset();
    tuneRequestId_ = -1;
    if (id < 0) return;
    if (pendingId_ == id) {
        pendingId_ = -1;
        pendingCmd_.reset();
        if (state_ == ApiState::OperationPending) state_ = ApiState::Ready;
    }
    Outcome o = ok ? Outcome::Success : (err == ErrorCode::Cancelled ? Outcome::Cancelled : Outcome::Failed);
    notifyFinished(id, Command::Tune, o, ok ? std::nullopt : err);
}

void NativeIptv::cancelTune(ErrorCode err) {
    if (!tuneTarget_) return;
    if (tuneRoute_ && tuneRoute_ != activeRoute_) closeRoute(tuneRoute_);
    finishTune(false, err);
}

void NativeIptv::closeRoute(std::shared_ptr<MediaRoute> route) {
    if (route) io_.execute([route] { route->close(); });
}

// ------------------------------------------------------------------ reprodukcija (SC-03, MW-09)

/** P13: nova sesija ili kraj – odbacuje čitač, operaciju koja čeka prvi kadar i poziciju pauze. */
void NativeIptv::deactivatePlayback() {
    playToken_++;
    player_.stop();
    closeReaders();
    Done d = std::move(pendingFirstFrame_);
    pendingFirstFrame_ = nullptr;
    play_ = Play::Inactive;
    pausePts_ = pauseOffset_ = lastPts_ = -1;
    pauseQuality_ = -1;
    videoAvailable_ = false;
    if (d) d(false, "otkazano");
}

/** Priprema čitanja bafera od reproduktivne pozicije; done se poziva na prvi kadar (ili grešku). */
bool NativeIptv::preparePlayback(int64_t offset, bool play, PlaybackMode modeOnFirstFrame, Done done) {
    std::shared_ptr<TimeshiftBuffer::Reader> reader = buffer_.openReader(offset);
    if (!reader) return false;
    closeReaders(); // prethodni čitač (player ga posle pripreme više ne koristi)
    int64_t readerId;
    {
        std::lock_guard<std::mutex> g(readersMutex_);
        readerId = nextReaderId_++;
        readers_[readerId] = reader;
    }
    int64_t token = ++playToken_;
    lastPts_ = -1; // prikazana pozicija pripada novoj pripremi (kao currentPts u ExoPlayer adapteru)
    Done old = std::move(pendingFirstFrame_);
    pendingFirstFrame_ = std::move(done);
    modeAfterFirstFrame_ = modeOnFirstFrame;
    player_.prepare(token, readerId, buffer_.keyPtsAt(offset), play);
    if (old) old(false, "zamenjeno novom pripremom");
    return true;
}

/** P01: bafer ima reproduktivnu poziciju – reprodukcija od najnovije pozicije (LIVE). */
bool NativeIptv::startLive() {
    int64_t pos = buffer_.newestPlayable();
    if (pos < 0) return false;
    deactivatePlayback();
    play_ = Play::Starting;
    int64_t token = tuneToken_;
    if (!preparePlayback(pos, true, PlaybackMode::Live,
                         [this, token](bool ok, const std::string &err) { onTunePlaybackReady(token, ok, err); })) {
        play_ = Play::Inactive;
        return false;
    }
    diag_.i(kPlay, "STARTING od pozicije " + std::to_string(pos));
    return true;
}

/** M02: prvi kadar nove sesije – potvrda promene servisa (ili neuspeh reprodukcije). */
void NativeIptv::onTunePlaybackReady(int64_t token, bool ok, const std::string &error) {
    if (token != tuneToken_ || !tuneTarget_ || activeRoute_ != tuneRoute_) return;
    if (!ok) {
        if (error == "otkazano" || error == "zamenjeno novom pripremom") return;
        finishTune(false, ErrorCode::MediaError);
        enterRecovering("reprodukcija nije uspela: " + error);
        return;
    }
    diag_.i(kSession, "ACTIVE: " + describe(*activeService_) + " (sesija " + std::to_string(sessionId_) + ", ruta "
            + std::to_string(activeRoute_->routeId) + ")");
    finishTune(true, std::nullopt);
}

/** Zajednička provera konflikta: tokom promene servisa ili druge operacije – BUSY (P3, FR-033.03/04, FR-046.05/06). */
std::optional<Ack> NativeIptv::rejectWhileBusy() {
    if (!accepting()) return Ack::rejected(ErrorCode::InvalidState);
    if (tuneTarget_ || pendingCmd_ == Command::Tune) {
        showNotice(Notice::WaitForChannelChange);
        return Ack::rejected(ErrorCode::Busy);
    }
    if (pendingCmd_) return Ack::rejected(ErrorCode::Busy);
    if (!activeService_) return Ack::rejected(ErrorCode::InvalidState);
    return std::nullopt;
}

/** Završetak lokalne operacije (Pause, Resume, Go LIVE): slot se oslobađa samo za aktuelni zahtev. */
void NativeIptv::completeLocal(int64_t id, Command cmd, bool ok, std::optional<ErrorCode> err) {
    if (pendingId_ == id) {
        pendingId_ = -1;
        pendingCmd_.reset();
        if (state_ == ApiState::OperationPending) state_ = ApiState::Ready;
    }
    notifyFinished(id, cmd, ok ? Outcome::Success : Outcome::Failed, ok ? std::nullopt : err);
    publishStatus();
}

/** P03: pamti stvarnu poziciju P i kvalitet; prijem i upis se ne zaustavljaju (FR-024.02–05). */
Ack NativeIptv::pause() {
    return loop_.call([&]() -> Ack {
        if (auto busy = rejectWhileBusy()) return *busy;
        if (play_ != Play::Live && play_ != Play::Delayed) return Ack::rejected(ErrorCode::InvalidState); // FR-024.01
        int64_t id = nextRequestId_++;
        setPending(id, Command::Pause);
        pausePts_ = player_.currentPts();
        pauseOffset_ = pausePts_ >= 0 ? buffer_.playableForPtsOrOldest(pausePts_) : -1;
        std::shared_ptr<const Segment> seg = pausePts_ >= 0 ? buffer_.segmentForPts(pausePts_) : nullptr;
        pauseQuality_ = seg ? int(seg->quality) : -1;
        player_.pause();
        play_ = Play::Paused;
        diag_.i(kPlay, "PAUSED na PTS " + std::to_string(pausePts_) + " (ključni kadar na poziciji "
                + std::to_string(pauseOffset_) + ", zaostatak " + std::to_string(lagMs()) + " ms)");
        loop_.post([this, id] { completeLocal(id, Command::Pause, true, std::nullopt); });
        return Ack::accepted(id);
    });
}

/**
 * P04/P05: nastavak od pozicije pauze ako je dostupna (FR-025.02), inače od najstarije reproduktivne pozicije
 * uz obaveštenje (FR-026.01–03). Režim DELAYED ili LIVE prema zaostatku (FR-025.03, t. 13).
 */
Ack NativeIptv::resume() {
    return loop_.call([&]() -> Ack {
        if (auto busy = rejectWhileBusy()) return *busy;
        if (play_ != Play::Paused) return Ack::rejected(ErrorCode::InvalidState); // FR-025.01
        int64_t id = nextRequestId_++;
        setPending(id, Command::Resume);
        Done done = [this, id](bool ok, const std::string &) {
            completeLocal(id, Command::Resume, ok, ErrorCode::BufferExpired);
        };
        if (pauseOffset_ >= 0 && buffer_.isAvailable(pauseOffset_)) {
            int64_t lag = buffer_.lagMsForPts(pausePts_);
            PlaybackMode m = lag > cfg_.liveThresholdMs ? PlaybackMode::Delayed : PlaybackMode::Live;
            diag_.i(kPlay, "nastavak od pozicije pauze " + std::to_string(pauseOffset_) + ", zaostatak "
                    + std::to_string(lag) + " ms → " + (m == PlaybackMode::Live ? "LIVE" : "DELAYED"));
            if (preparePlayback(pauseOffset_, true, m, done)) return Ack::accepted(id);
        }
        int64_t oldest = buffer_.oldestPlayable();
        if (oldest >= 0) {
            diag_.w(kPlay, "pozicija pauze prepisana – nastavak od najstarije reproduktivne pozicije "
                    + std::to_string(oldest));
            showNotice(Notice::PausePositionExpired);                                   // FR-026.03
            if (preparePlayback(oldest, true, PlaybackMode::Delayed, done)) return Ack::accepted(id); // FR-026.02
        }
        loop_.post([this, id] { completeLocal(id, Command::Resume, false, ErrorCode::BufferExpired); });
        return Ack::accepted(id);
    });
}

/** P06: najnovija reproduktivna pozicija, ista sesija, bez RTSP komande (FR-027.01–04); bafer se čuva. */
Ack NativeIptv::goLive() {
    return loop_.call([&]() -> Ack {
        if (auto busy = rejectWhileBusy()) return *busy;
        if (play_ != Play::Paused && play_ != Play::Delayed) return Ack::rejected(ErrorCode::InvalidState); // FR-027.01
        if (signalLost_) { // t. 18
            showNotice(Notice::SignalUnavailable);
            return Ack::rejected(ErrorCode::NotAvailable);
        }
        int64_t id = nextRequestId_++;
        setPending(id, Command::GoLive);
        int64_t pos = buffer_.newestPlayable();
        bool started = pos >= 0 && preparePlayback(pos, true, PlaybackMode::Live, [this, id](bool ok, const std::string &) {
            completeLocal(id, Command::GoLive, ok, ErrorCode::MediaError);
        });
        if (!started) loop_.post([this, id] { completeLocal(id, Command::GoLive, false, ErrorCode::MediaError); });
        return Ack::accepted(id);
    });
}

/** Periodično (svake sekunde): pozicija prikaza i prelaz DELAYED → LIVE kad se dostigne prag (P07, FR-029.02). */
void NativeIptv::tickPlayback() {
    int64_t pts = player_.currentPts();
    if (pts >= 0 && play_ != Play::Paused) lastPts_ = pts;
    if (play_ == Play::Delayed) {
        int64_t lag = lagMs();
        if (lag >= 0 && lag <= cfg_.liveThresholdMs) {
            play_ = Play::Live;
            diag_.i(kPlay, "DELAYED → LIVE (zaostatak " + std::to_string(lag) + " ms)");
        }
    }
}

/** FR-029.01/03: zaostatak prikazane pozicije za LIVE ivicom (u pauzi – pozicije pauze). */
int64_t NativeIptv::lagMs() {
    int64_t pts = play_ == Play::Paused ? pausePts_ : (lastPts_ >= 0 ? lastPts_ : player_.currentPts());
    if (pts < 0) return 0;
    int64_t lag = buffer_.lagMsForPts(pts);
    if (lag < 0) return buffer_.window().availableMs(); // pozicija je prepisana: najveći mogući zaostatak
    return lag;
}

bool NativeIptv::atLive() { return play_ != Play::Paused && lagMs() <= cfg_.liveThresholdMs; }

/** FR-034.01–03: kvalitet segmenta na poziciji prikaza; u pauzi – na poziciji pauze. */
int NativeIptv::playingQuality() {
    if (play_ == Play::Paused) return pauseQuality_;
    int64_t pts = lastPts_ >= 0 ? lastPts_ : player_.currentPts();
    std::shared_ptr<const Segment> s = pts >= 0 ? buffer_.segmentForPts(pts) : nullptr;
    return s ? int(s->quality) : -1;
}

void NativeIptv::closeReaders() {
    std::map<int64_t, std::shared_ptr<TimeshiftBuffer::Reader>> old;
    {
        std::lock_guard<std::mutex> g(readersMutex_);
        old.swap(readers_);
    }
    for (auto &r : old) buffer_.closeReader(r.second);
}

int NativeIptv::read(int64_t readerId, uint8_t *dst, int len, int64_t timeoutMs) {
    std::shared_ptr<TimeshiftBuffer::Reader> r;
    {
        std::lock_guard<std::mutex> g(readersMutex_);
        auto it = readers_.find(readerId);
        if (it == readers_.end()) return TimeshiftBuffer::kReadClosed;
        r = it->second;
    }
    return buffer_.read(*r, dst, 0, len, timeoutMs);
}

/** P02: prvi kadar posle pripreme – režim prema pripremi (LIVE / ODLOŽENO / PAUZA). */
void NativeIptv::onFirstFrame(int64_t token) {
    loop_.post([this, token] {
        if (token != playToken_) return; // zastareo događaj (FR-046.04)
        videoAvailable_ = true;
        if (modeAfterFirstFrame_) {
            play_ = *modeAfterFirstFrame_ == PlaybackMode::Live      ? Play::Live
                    : *modeAfterFirstFrame_ == PlaybackMode::Delayed ? Play::Delayed
                                                                     : Play::Paused;
        }
        diag_.i(kPlay, std::string("prvi kadar → ") + (play_ == Play::Live ? "LIVE" : play_ == Play::Delayed ? "DELAYED" : "PAUSED"));
        Done d = std::move(pendingFirstFrame_);
        pendingFirstFrame_ = nullptr;
        if (d) d(true, "");
        publishStatus();
    });
}

/** Tokom odložene reprodukcije sledeći deo je prepisan: skok na najstariji dostupni deo (t. 14). */
void NativeIptv::onReadExpired(int64_t token) {
    loop_.post([this, token] {
        if (token != playToken_ || play_ == Play::Inactive) return;
        if (play_ == Play::Paused && !pendingFirstFrame_) {
            // Player je u pauzi čitao unapred, a taj deo je prepisan; o nastavku odlučuje resume() (FR-026).
            diag_.i(kPlay, "u pauzi: deo koji je player učitao unapred je prepisan (bez akcije do nastavka)");
            return;
        }
        int64_t oldest = buffer_.oldestPlayable();
        if (oldest < 0) {
            play_ = Play::Stalled;
            return;
        }
        if (pendingFirstFrame_) {
            // Priprema (npr. nastavak od najstarijeg dela) je prepisana pre prvog kadra: ponavlja se od nove
            // najstarije pozicije, a operacija koja čeka prvi kadar ostaje ista.
            diag_.w(kPlay, "pozicija pripreme prepisana pre prvog kadra – ponovo od najstarijeg dela");
            Done d = std::move(pendingFirstFrame_);
            pendingFirstFrame_ = nullptr;
            PlaybackMode m = modeAfterFirstFrame_.value_or(PlaybackMode::Delayed);
            int64_t pos = m == PlaybackMode::Live ? buffer_.newestPlayable() : oldest; // LIVE ostaje LIVE (kao Java)
            if (!preparePlayback(pos, true, m, d) && d) d(false, "nema dostupnog sadržaja");
            return;
        }
        diag_.w(kPlay, "pozicija čitanja prepisana – nastavak od najstarijeg dela");
        showNotice(Notice::PausePositionExpired);
        preparePlayback(oldest, true, PlaybackMode::Delayed, nullptr);
    });
}

/** P11: greška playera – reprodukcija stoji; operacija koja čeka prvi kadar dobija neuspeh. */
void NativeIptv::onPlaybackError(int64_t token, const std::string &message) {
    loop_.post([this, token, message] {
        if (token != playToken_) return;
        diag_.e(kPlay, "greška playera: " + message);
        play_ = Play::Stalled;
        videoAvailable_ = false;
        Done d = std::move(pendingFirstFrame_);
        pendingFirstFrame_ = nullptr;
        if (d) d(false, message);
        publishStatus();
    });
}

// ------------------------------------------------------------------ promena kvaliteta (SC-02 M05–M08)

/**
 * Ručni izbor kvaliteta samo u LIVE režimu bez konfliktne operacije (FR-031.02, FR-033); isti kvalitet ne menja
 * reprodukciju (FR-031.06). Neuspeh čuva prethodni kvalitet i bafer (FR-037).
 */
Ack NativeIptv::setQuality(Quality q) {
    return loop_.call([&]() -> Ack {
        if (auto busy = rejectWhileBusy()) return *busy;
        if (play_ != Play::Live) { // FR-033.01/02
            showNotice(Notice::QualityOnlyInLive);
            return Ack::rejected(ErrorCode::InvalidState);
        }
        if (signalLost_) {
            showNotice(Notice::SignalUnavailable);
            return Ack::rejected(ErrorCode::NotAvailable);
        }
        int64_t id = nextRequestId_++;
        if (q == globalQuality_) {
            notifyFinished(id, Command::SetQuality, Outcome::Success, std::nullopt);
            return Ack::accepted(id);
        }
        setPending(id, Command::SetQuality);
        switchQuality(q, id);
        publishStatus();
        return Ack::accepted(id);
    });
}

/** M05: kandidat drugog kvaliteta istog servisa; postojeći bafer i kvalitet ostaju do potvrde (make-before-break). */
void NativeIptv::switchQuality(Quality q, int64_t requestId) {
    auto cand = std::make_shared<MediaRoute>(nextRouteId_++, activeService_->id, q, activeService_->locator(q), clock_,
                                             diag_, cfg_.rtspTimeoutMs, cfg_.receiveLossTimeoutMs);
    candidate_ = cand;
    candidateQuality_ = q;
    qualityRequestId_ = requestId;
    commitRequested_ = false;
    buffer_.beginCandidate(cand->routeId, q);
    cand->addSink(&buffer_);
    diag_.i(kSession, std::string("SWITCHING_QUALITY → ") + qualityName(q) + " (kandidat ruta "
            + std::to_string(cand->routeId) + ")");
    qualityDeadline_ = loop_.schedule([this, cand] { onQualityTimeout(cand); }, cfg_.qualityTimeoutMs);
    io_.execute([this, cand] {
        try {
            cand->open(RtspClient::Transport::TcpInterleaved);
            loop_.post([this, cand] { onCandidateOpened(cand); });
        } catch (const std::exception &e) {
            std::string why = e.what();
            loop_.post([this, cand, why] { failQualitySwitch(cand, "RTSP: " + why); });
        }
    });
}

void NativeIptv::onCandidateOpened(std::shared_ptr<MediaRoute> c) {
    if (c != candidate_) {
        closeRoute(c);
        return;
    }
    qualityPoll_ = loop_.scheduleRepeating([this, c] {
        if (c != candidate_) {
            loop_.cancel(qualityPoll_);
            qualityPoll_ = 0;
            return;
        }
        if (!commitRequested_ && buffer_.candidateReady()) { // FR-031.04: spreman tok
            commitRequested_ = buffer_.requestCommit();
            if (commitRequested_ && (signalLost_ || !activeRoute_ || activeRoute_->receiver().isLost())) {
                buffer_.commitCandidateNow(); // stara isporuka ne radi (M08)
            }
        }
    }, 50);
}

/** M06: granica G upisana – nova ruta je aktivna, globalni kvalitet potvrđen, stara ruta se zatvara. */
void NativeIptv::onQualityBoundary(int64_t routeId, Quality q) {
    if (!candidate_ || candidate_->routeId != routeId) return;
    std::shared_ptr<MediaRoute> old = activeRoute_;
    std::shared_ptr<MediaRoute> c = candidate_;
    stopWatchdog();
    activeRoute_ = c;
    attachRoute(c);
    streamInfo_.newRoute(c, *activeService_, q); // FR-040.04/05
    globalQuality_ = q; // FR-031.05, FR-035.02
    candidate_.reset();
    loop_.cancel(qualityDeadline_);
    loop_.cancel(qualityPoll_);
    qualityDeadline_ = qualityPoll_ = 0;
    if (signalLost_) {
        signalLost_ = false;
        stopRecovery();
        clearNotice(Notice::NoSignal);
    }
    if (old && old != c) closeRoute(old);
    diag_.i(kSession, std::string("kvalitet potvrđen: ") + qualityName(q) + " (ruta " + std::to_string(c->routeId) + ")");
    finishQuality(true, std::nullopt);
}

void NativeIptv::onQualityTimeout(std::shared_ptr<MediaRoute> c) {
    if (c != candidate_) return;
    if (buffer_.candidateReady() && buffer_.commitCandidateNow()) return; // granica stiže kao događaj
    failQualitySwitch(c, "istekao rok od " + std::to_string(cfg_.qualityTimeoutMs) + " ms");
}

/** M07: kandidat se odbacuje; prethodni kvalitet i bafer ostaju (FR-037.01–04). */
void NativeIptv::failQualitySwitch(std::shared_ptr<MediaRoute> c, const std::string &reason) {
    if (c != candidate_) {
        closeRoute(c);
        return;
    }
    diag_.w(kSession, "promena kvaliteta nije uspela: " + reason);
    buffer_.abortCandidate();
    closeRoute(c);
    candidate_.reset();
    loop_.cancel(qualityDeadline_);
    loop_.cancel(qualityPoll_);
    qualityDeadline_ = qualityPoll_ = 0;
    showNotice(Notice::QualityChangeFailed);
    finishQuality(false, ErrorCode::MediaError);
}

void NativeIptv::cancelQualitySwitch(ErrorCode reason) {
    if (!candidate_) return;
    buffer_.abortCandidate();
    closeRoute(candidate_);
    candidate_.reset();
    loop_.cancel(qualityDeadline_);
    loop_.cancel(qualityPoll_);
    qualityDeadline_ = qualityPoll_ = 0;
    finishQuality(false, reason);
}

void NativeIptv::finishQuality(bool ok, std::optional<ErrorCode> err) {
    int64_t id = qualityRequestId_;
    qualityRequestId_ = -1;
    if (id < 0) return;
    if (pendingId_ == id) {
        pendingId_ = -1;
        pendingCmd_.reset();
        if (state_ == ApiState::OperationPending) state_ = ApiState::Ready;
    }
    Outcome o = ok ? Outcome::Success : (err == ErrorCode::Cancelled ? Outcome::Cancelled : Outcome::Failed);
    notifyFinished(id, Command::SetQuality, o, ok ? std::nullopt : err);
    publishStatus();
}

// ------------------------------------------------------------------ prijem, gubitak i oporavak (M09–M11)

/** Nadzor prijema rute: prekid (3 s bez paketa) i obnova; prekid RTSP veze je takođe prekid prijema. */
void NativeIptv::attachRoute(const std::shared_ptr<MediaRoute> &r) {
    int64_t id = r->routeId;
    r->receiver().setListener([this, id](int64_t) { loop_.post([this, id] { onReceiveLost(id); }); },
                              [this, id](int64_t) { loop_.post([this, id] { onReceiveRestored(id); }); });
    r->rtsp().setConnectionListener([this, id](const std::string &) { loop_.post([this, id] { onReceiveLost(id); }); });
    if (!r->hasSink(&buffer_)) r->addSink(&buffer_);
    std::weak_ptr<MediaRoute> weak = r;
    watchdog_ = loop_.scheduleRepeating([weak] {
        if (auto route = weak.lock()) route->receiver().checkTimeout();
    }, 250);
}

void NativeIptv::stopWatchdog() {
    loop_.cancel(watchdog_);
    watchdog_ = 0;
}

/** M09: prekid prijema – obaveštenje i automatski reconnect; bafer se ne briše (FR-044.01, FR-045.01). */
void NativeIptv::onReceiveLost(int64_t routeId) {
    if (!activeRoute_ || routeId != activeRoute_->routeId) return;
    if (signalLost_) { // i obnovljena ruta je ostala bez podataka: sledeći pokušaj
        if (!retryRoute_) scheduleRetry();
        return;
    }
    if (candidate_ && buffer_.candidateReady()) {
        buffer_.commitCandidateNow(); // M08: prelazak na kandidata koji radi
        return;
    }
    enterRecovering("prekid prijema na ruti " + std::to_string(routeId));
}

void NativeIptv::enterRecovering(const std::string &reason) {
    diag_.w(kSession, "RECOVERING: " + reason);
    signalLost_ = true;
    recoveringSinceMs_ = clock_.monotonicMs();
    showNotice(Notice::NoSignal);
    scheduleRetry();
    publishStatus();
}

/** Ista ruta ponovo isporučuje pakete (M10). */
void NativeIptv::onReceiveRestored(int64_t routeId) {
    if (!activeRoute_ || routeId != activeRoute_->routeId || !signalLost_) return;
    recovered();
}

void NativeIptv::recovered() {
    signalLost_ = false;
    stopRecovery();
    clearNotice(Notice::NoSignal); // FR-044.02
    diag_.i(kSession, "prijem obnovljen");
    publishStatus();
}

/** Politika pokušaja (t. 18): svake 2 s tokom prvih 30 s, zatim svakih 10 s, dok je aplikacija otvorena. */
void NativeIptv::scheduleRetry() {
    loop_.cancel(retryTimer_);
    int64_t since = clock_.monotonicMs() - recoveringSinceMs_;
    int64_t delay = since < cfg_.retryFastWindowMs ? cfg_.retryFastMs : cfg_.retrySlowMs;
    retryTimer_ = loop_.schedule([this] { retry(); }, delay);
}

void NativeIptv::retry() {
    retryTimer_ = 0;
    if (!signalLost_ || !activeService_ || retryRoute_ || tuneTarget_) return;
    Service s = *activeService_;
    auto r = std::make_shared<MediaRoute>(nextRouteId_++, s.id, globalQuality_, s.locator(globalQuality_), clock_, diag_,
                                          cfg_.rtspTimeoutMs, cfg_.receiveLossTimeoutMs);
    retryRoute_ = r;
    diag_.i(kSession, "ponovno povezivanje: " + describe(s) + " " + qualityName(globalQuality_) + " (ruta "
            + std::to_string(r->routeId) + ")");
    io_.execute([this, r] {
        try {
            r->prepare(RtspClient::Transport::TcpInterleaved);
            loop_.post([this, r] { onRetryOpened(r); });
        } catch (const std::exception &e) {
            std::string why = e.what();
            loop_.post([this, r, why] {
                if (retryRoute_ != r) return;
                retryRoute_.reset();
                closeRoute(r);
                diag_.w(kSession, "pokušaj nije uspeo: " + why);
                if (signalLost_) scheduleRetry();
            });
        }
    });
}

void NativeIptv::onRetryOpened(std::shared_ptr<MediaRoute> r) {
    if (retryRoute_ != r || !signalLost_ || !activeService_ || activeService_->id != r->serviceId) {
        if (retryRoute_ == r) retryRoute_.reset();
        closeRoute(r);
        return;
    }
    retryRoute_.reset();
    std::shared_ptr<MediaRoute> old = activeRoute_;
    stopWatchdog();
    buffer_.continueWithRoute(r->routeId, r->quality); // isti servis: bafer se čuva, granica na nastavku
    activeRoute_ = r;
    attachRoute(r);
    streamInfo_.newRoute(r, *activeService_, r->quality);
    if (old) closeRoute(old);
    io_.execute([this, r] {
        try {
            r->start();
        } catch (const std::exception &) {
            int64_t id = r->routeId;
            loop_.post([this, id] { onReceiveLost(id); });
        }
    });
    // Obnova se potvrđuje tek kada nova ruta stvarno isporučuje podatke (FR-045.02).
    loop_.cancel(retryPoll_);
    retryPoll_ = loop_.scheduleRepeating([this, r] {
        if (activeRoute_ != r || !signalLost_) {
            loop_.cancel(retryPoll_);
            retryPoll_ = 0;
            return;
        }
        if (r->receiver().stats().tsPackets > 0) {
            loop_.cancel(retryPoll_);
            retryPoll_ = 0;
            recovered();
            if (play_ == Play::Inactive || play_ == Play::Stalled) { // reprodukcija je stala: ponovo od LIVE
                loop_.cancel(restartPoll_);
                restartPoll_ = loop_.scheduleRepeating([this] {
                    if ((play_ != Play::Inactive && play_ != Play::Stalled) || startLive()) {
                        loop_.cancel(restartPoll_);
                        restartPoll_ = 0;
                    }
                }, 100);
            }
        }
    }, 100);
}

void NativeIptv::stopRecovery() {
    loop_.cancel(retryTimer_);
    loop_.cancel(retryPoll_);
    loop_.cancel(restartPoll_);
    retryTimer_ = retryPoll_ = restartPoll_ = 0;
    if (retryRoute_) {
        closeRoute(retryRoute_);
        retryRoute_.reset();
    }
}

// ------------------------------------------------------------------ kraj sesije i gašenje

void NativeIptv::endTvSession() {
    loop_.call([&] {
        cancelQualitySwitch(ErrorCode::Cancelled);
        cancelTune(ErrorCode::Cancelled);
        stopRecovery();
        stopWatchdog();
        deactivatePlayback();
        closeRoute(activeRoute_);
        activeRoute_.reset();
        activeService_.reset();
        signalLost_ = false;
        buffer_.release();
        clearNotice(Notice::NoSignal);
        streamInfo_.clear();
        publishStreamInfo();
        diag_.i(kSession, "sesija oslobođena");
        publishStatus();
        return 0;
    });
}

Ack NativeIptv::release() {
    Ack ack = Ack::rejected(ErrorCode::InvalidState);
    try {
        ack = loop_.call([&]() -> Ack {
            if (state_ == ApiState::Closed || state_ == ApiState::Releasing) return Ack::rejected(ErrorCode::InvalidState);
            int64_t id = nextRequestId_++;
            state_ = ApiState::Releasing;
            loop_.cancel(tick_);
            loop_.cancel(catalogRetry_);
            loop_.cancel(epgTimer_);
            loop_.cancel(epgReload_);
            tick_ = catalogRetry_ = epgTimer_ = epgReload_ = 0;
            cancelQualitySwitch(ErrorCode::Cancelled);
            cancelTune(ErrorCode::Cancelled);
            stopRecovery();
            stopWatchdog();
            deactivatePlayback();
            closeRoute(activeRoute_);
            activeRoute_.reset();
            activeService_.reset();
            streamInfo_.clear();
            buffer_.release();
            state_ = ApiState::Closed;
            diag_.i(kApi, "#" + std::to_string(id) + " RELEASE → SUCCESS");
            listener_.onOperationFinished(id, Command::Release, Outcome::Success, std::nullopt);
            return Ack::accepted(id);
        });
    } catch (const std::exception &) {
        state_ = ApiState::Closed;
    }
    loop_.shutdown();
    io_.shutdown();
    return ack;
}

// ------------------------------------------------------------------ zvuk (HLR-014–019)

/** FR-014/015: ograničeno na 0–100; promena jačine tokom mute-a uključuje zvuk (t. 21), kao Java ulaz. */
Ack NativeIptv::volumeStep(int direction) {
    return loop_.call([&] {
        volume_ = std::clamp(volume_ + (direction > 0 ? cfg_.volumeStep : -cfg_.volumeStep), 0, 100);
        muted_ = false;
        applyVolume();
        return volumeDone();
    });
}

Ack NativeIptv::setVolume(int level) {
    return loop_.call([&] {
        volume_ = std::clamp(level, 0, 100);
        muted_ = false;
        applyVolume();
        return volumeDone();
    });
}

Ack NativeIptv::setMuted(bool muted) {
    return loop_.call([&] {
        muted_ = muted;
        applyVolume();
        return volumeDone();
    });
}

Ack NativeIptv::toggleMute() {
    return loop_.call([&] {
        muted_ = !muted_;
        applyVolume();
        return volumeDone();
    });
}

void NativeIptv::applyVolume() {
    loop_.post([this] { listener_.onVolumeOutput(muted_ ? 0.0f : float(volume_) / 100.0f); });
}

Ack NativeIptv::volumeDone() {
    if (state_ == ApiState::Closed || state_ == ApiState::Releasing) return Ack::rejected(ErrorCode::InvalidState);
    int64_t id = nextRequestId_++;
    notifyFinished(id, Command::Volume, Outcome::Success, std::nullopt);
    publishStatus();
    return Ack::accepted(id);
}

// ------------------------------------------------------------------ zajednička mehanika

void NativeIptv::setPending(int64_t id, Command cmd) {
    pendingId_ = id;
    pendingCmd_ = cmd;
    state_ = ApiState::OperationPending;
}

/** Završni događaj se uvek šalje posle Ack-a (kroz red petlje), tačno jednom po zahtevu. */
void NativeIptv::notifyFinished(int64_t id, Command cmd, Outcome o, std::optional<ErrorCode> err) {
    diag_.i(kApi, "#" + std::to_string(id) + " " + commandName(cmd) + " → " + outcomeName(o)
            + (err ? std::string(" (") + errorName(*err) + ")" : ""));
    loop_.post([this, id, cmd, o, err] { listener_.onOperationFinished(id, cmd, o, err); });
}

void NativeIptv::showNotice(Notice n) {
    if (noticePersistent(n) && !activeNotices_.insert(n).second) return;
    listener_.onNotice(n, true);
}

void NativeIptv::clearNotice(Notice n) {
    if (activeNotices_.erase(n) > 0) listener_.onNotice(n, false);
}

void NativeIptv::publishStreamInfo() { listener_.onStreamInfo(streamInfo_.snapshot()); }

void NativeIptv::publishStatus() {
    StatusSnapshot s;
    if (activeService_) s.serviceId = activeService_->id;
    s.sessionId = sessionId_;
    s.routeId = activeRoute_ ? activeRoute_->routeId : -1;
    switch (play_) {
        case Play::Live: s.mode = int(PlaybackMode::Live); break;
        case Play::Paused: s.mode = int(PlaybackMode::Paused); break;
        case Play::Delayed: s.mode = int(PlaybackMode::Delayed); break;
        case Play::Stalled: s.mode = modeAfterFirstFrame_ ? int(*modeAfterFirstFrame_) : -1; break;
        default: s.mode = -1;
    }
    s.lagMs = lagMs();
    s.atLive = atLive();
    s.playingQuality = playingQuality();
    s.selectedQuality = int(globalQuality_);
    s.pendingQuality = candidate_ ? int(candidateQuality_) : -1; // „→ HIGH (u toku)“ (t. 15)
    s.tuning = tuneTarget_.has_value();
    s.volume = volume_;
    s.muted = muted_;
    s.videoAvailable = videoAvailable_;
    s.signalLost = signalLost_;
    s.bufferedMs = buffer_.window().availableMs();
    listener_.onStatus(s);
}

} // namespace m11
