// MW-01 IPTV API nativnog middleware-a (C++). Fasada prima komande, odmah vraća Ack i kasnije šalje tačno jedan
// operationFinished po prihvaćenom zahtevu; potvrđeno stanje objavljuje kroz onStatus. Sve odluke se donose u
// jednoj niti (EventLoop); blokirajući RTSP/HTTP pozivi idu u IoExecutor.
//
// Obim (koraci 7–9): katalog servisa i EPG (REST), promena servisa sa zappingom (stari servis radi dok nova RTSP
// sesija ne krene, noviji zahtev zamenjuje stariji, FR-046), lokalna reprodukcija iz Timeshift bafera kroz player
// (PAL): LIVE, pauza, nastavak, ODLOŽENO, Go LIVE i zaostatak (SC-03), promena kvaliteta (make-before-break,
// FR-031–037), prekid prijema i ponovno povezivanje (FR-044/045), zvuk, kraj TV sesije i gašenje.
// Stream Info (tehnički panel) dolazi u koraku 11.
#pragma once

#include "Codes.h"
#include "m11/buffer/TimeshiftBuffer.h"
#include "m11/platform/Clock.h"
#include "m11/platform/Diag.h"
#include "m11/platform/EventLoop.h"
#include "m11/service/Services.h"
#include "m11/session/MediaRoute.h"
#include "m11/stream/StreamInfoTracker.h"

#include <atomic>
#include <map>
#include <memory>
#include <mutex>
#include <optional>
#include <set>
#include <string>
#include <vector>

namespace m11 {

struct NativeConfig {
    std::string restBaseUrl = "http://10.0.2.2:8080";
    int restTimeoutMs = 4'000;
    int64_t bufferCapacityMs = 60'000;
    int64_t bufferMaxBytes = int64_t(96) << 20;
    int rtspTimeoutMs = 4'000;
    int64_t tuneTimeoutMs = 8'000;
    int64_t receiveLossTimeoutMs = 3'000;
    int64_t catalogRetryMs = 5'000;
    int volumeStep = 5;
    int initialVolume = 50;
    int64_t statusTickMs = 1'000;
    /** Zaostatak ispod praga prikazuje se kao LIVE (t. 13, FR-029.04). */
    int64_t liveThresholdMs = 2'000;
    /** Rok za promenu kvaliteta (t. 15). */
    int64_t qualityTimeoutMs = 5'000;
    /** Ponovni pokušaji posle prekida: svake 2 s tokom prvih 30 s, zatim svakih 10 s (t. 18). */
    int64_t retryFastMs = 2'000;
    int64_t retryFastWindowMs = 30'000;
    int64_t retrySlowMs = 10'000;
    /** „PAT/PMT nisu primljeni“ posle 5 s (t. 22). */
    int64_t psiTimeoutMs = 5'000;
    int64_t epgHorizonMs = int64_t(24) * 3'600'000;
    int64_t epgMaxAgeMs = 5 * 60'000;
};

/** Potvrđeno stanje (API 9.8 PlaybackStatus); kvalitet -1 = nema. */
struct StatusSnapshot {
    std::string serviceId; // prazno = nema aktivnog servisa
    int64_t sessionId = 0;
    int64_t routeId = -1;
    int mode = -1; // PlaybackMode ordinal ili -1
    int64_t lagMs = 0;
    bool atLive = true;
    int playingQuality = -1;
    int selectedQuality = -1;
    int pendingQuality = -1;
    bool tuning = false;
    int volume = 0;
    bool muted = false;
    bool videoAvailable = false;
    bool signalLost = false;
    int64_t bufferedMs = 0;
};

/** Događaji ka aplikaciji (preko JNI-ja). Pozivaju se samo iz niti petlje. */
class ApiListener {
public:
    virtual ~ApiListener() = default;
    virtual void onStatus(const StatusSnapshot &s) = 0;
    virtual void onServices(const std::vector<Service> &services) = 0;
    virtual void onOperationFinished(int64_t requestId, Command cmd, Outcome outcome, std::optional<ErrorCode> err) = 0;
    virtual void onNotice(Notice n, bool active) = 0;
    virtual void onEpgChanged() = 0;
    virtual void onVolumeOutput(float volume) = 0;
    /** Tehnički panel (MW-12): pri promeni i jednom u sekundi; serviceId prazan = nema aktivnog toka. */
    virtual void onStreamInfo(const StreamInfoSnapshot &info) = 0;
};

/** Ugovor prema playeru (MW-10 u Javi, PAL). Pozivi dolaze iz niti petlje. */
class NativePlayer {
public:
    virtual ~NativePlayer() = default;
    /** Pripremi čitanje čitača readerId (bafer) od ključnog kadra keyPts; token razlikuje pripreme. */
    virtual void prepare(int64_t token, int64_t readerId, int64_t keyPts, bool play) = 0;
    virtual void play() = 0;
    virtual void pause() = 0;
    virtual void stop() = 0;
    /** PTS (90 kHz) kadra koji se trenutno prikazuje, ili -1. */
    virtual int64_t currentPts() = 0;
};

class NativeIptv {
public:
    NativeIptv(NativeConfig cfg, ApiListener &listener, NativePlayer &player, Diag &diag, const Clock &clock,
               EventLoop::Task loopStart = {}, EventLoop::Task loopStop = {});
    ~NativeIptv();
    NativeIptv(const NativeIptv &) = delete;
    NativeIptv &operator=(const NativeIptv &) = delete;

    // ---------------------------------------------------------------- upiti (bezbedni iz bilo koje niti)
    ApiState state() const { return state_; }
    std::string adjacentServiceId(const std::string &fromServiceId, int direction);
    std::string serviceIdByNumber(int number);
    /** Emisije servisa u intervalu, po početku (FR-020). */
    std::vector<EpgEvent> getEpg(const std::string &serviceId, int64_t fromUtcMs, int64_t toUtcMs);
    /** Tekuća i sledeća emisija (FR-022). */
    NowNext getNowNext(const std::string &serviceId);
    bool isEpgStale();

    // ---------------------------------------------------------------- komande (Ack odmah)
    Ack initialize();
    Ack refreshServices();
    Ack refreshEpg();
    /** Pri otvaranju vodiča: osvežavanje samo ako su podaci stariji od 5 min ili neažurni (t. 12). */
    Ack ensureEpgFresh();
    Ack tune(const std::string &serviceId);
    Ack tuneDefault();
    Ack tuneNumber(int number);
    Ack zap(int direction);
    void reportInvalidNumber();
    /** Lokalna pauza: prijem i upis u bafer se nastavljaju (FR-024). */
    Ack pause();
    /** Nastavak od pozicije pauze, ili od najstarijeg dela ako je prepisana (FR-025/026). */
    Ack resume();
    /** Najnovija reproduktivna pozicija, ista sesija, bez RTSP komande (FR-027). */
    Ack goLive();
    /** Ručni izbor kvaliteta samo u LIVE režimu; neuspeh čuva prethodni kvalitet i bafer (FR-031–037). */
    Ack setQuality(Quality q);
    /** Poslednji TV ulaz je zatvoren: ruta, bafer i reprodukcija se oslobađaju; katalog ostaje. */
    void endTvSession();
    Ack volumeStep(int direction);
    Ack setVolume(int level);
    Ack setMuted(bool muted);
    Ack toggleMute();
    /** Ponovo primenjuje jačinu (npr. kad aplikacija postavi novi izlaz jačine). */
    void applyVolume();
    /** Završetak: otkazuju se zahtevi, rute se zatvaraju, niti se zaustavljaju i čekaju (NFR-N04). */
    Ack release();

    // ---------------------------------------------------------------- događaji playera (bilo koja nit)
    void onFirstFrame(int64_t token);
    void onReadExpired(int64_t token);
    void onPlaybackError(int64_t token, const std::string &message);

    // ---------------------------------------------------------------- čitanje bafera (nit playera)
    /** Broj bajtova, ili TimeshiftBuffer::kReadWait / kReadExpired / kReadClosed. */
    int read(int64_t readerId, uint8_t *dst, int len, int64_t timeoutMs);

    /** Za testove: bafer aktivnog servisa. */
    TimeshiftBuffer &buffer() { return buffer_; }

private:
    enum class Play { Inactive, Starting, Live, Paused, Delayed, Stalled };
    using Done = std::function<void(bool ok, const std::string &error)>;

    Ack tuneTo(const Service *target);
    void loadCatalog(int64_t id, bool initializing);
    void onCatalog(int64_t id, bool initializing, std::vector<Service> list, const std::string &error);
    void refreshEpgInternal(int64_t id);
    void scheduleEpgChange();
    void onTunePrepared(int64_t token, std::shared_ptr<MediaRoute> route);
    void onTuneFailed(int64_t token, std::shared_ptr<MediaRoute> route, const std::string &reason);
    void onTuneTimeout(int64_t token);
    void pollTuneReady(int64_t token);
    void finishTune(bool ok, std::optional<ErrorCode> err);
    void cancelTune(ErrorCode err);
    void closeRoute(std::shared_ptr<MediaRoute> route);
    void deactivatePlayback();
    bool startLive();
    void onTunePlaybackReady(int64_t token, bool ok, const std::string &error);
    bool preparePlayback(int64_t offset, bool play, PlaybackMode modeOnFirstFrame, Done done);
    void closeReaders();
    std::optional<Ack> rejectWhileBusy();
    void completeLocal(int64_t id, Command cmd, bool ok, std::optional<ErrorCode> err);
    void tickPlayback();
    int64_t lagMs();
    bool atLive();
    int playingQuality();

    // promena kvaliteta (M05–M08)
    void switchQuality(Quality q, int64_t requestId);
    void onCandidateOpened(std::shared_ptr<MediaRoute> c);
    void onQualityBoundary(int64_t routeId, Quality q);
    void onQualityTimeout(std::shared_ptr<MediaRoute> c);
    void failQualitySwitch(std::shared_ptr<MediaRoute> c, const std::string &reason);
    void cancelQualitySwitch(ErrorCode reason);
    void finishQuality(bool ok, std::optional<ErrorCode> err);

    // prijem, gubitak i oporavak (M09–M11)
    void attachRoute(const std::shared_ptr<MediaRoute> &r);
    void stopWatchdog();
    void onReceiveLost(int64_t routeId);
    void onReceiveRestored(int64_t routeId);
    void enterRecovering(const std::string &reason);
    void recovered();
    void scheduleRetry();
    void retry();
    void onRetryOpened(std::shared_ptr<MediaRoute> r);
    void stopRecovery();
    /** Zatvara sve rute odmah (gašenje: pre uništenja petlje, da povratni pozivi ruta ne stignu u nju). */
    void closeAllRoutesNow();
    void setPending(int64_t id, Command cmd);
    void notifyFinished(int64_t id, Command cmd, Outcome o, std::optional<ErrorCode> err);
    void showNotice(Notice n);
    void clearNotice(Notice n);
    Ack volumeDone();
    void publishStatus();
    void publishStreamInfo();
    bool accepting() const { return state_ == ApiState::Ready || state_ == ApiState::OperationPending; }

    const NativeConfig cfg_;
    ApiListener &listener_;
    NativePlayer &player_;
    Diag &diag_;
    const Clock &clock_;
    TimeshiftBuffer buffer_;
    RestClient rest_;
    ServiceCatalog catalog_;
    EpgManager epg_;
    StreamInfoTracker streamInfo_; // koristi loop_ tek posle konstrukcije (petlja je deklarisana poslednja)
    std::atomic<ApiState> state_{ApiState::New};

    // čitači bafera koje player koristi (pristup i iz niti playera)
    std::mutex readersMutex_;
    std::map<int64_t, std::shared_ptr<TimeshiftBuffer::Reader>> readers_;
    int64_t nextReaderId_ = 1;

    // sve ispod se menja samo u niti petlje
    int64_t nextRequestId_ = 1;
    int64_t pendingId_ = -1;
    std::optional<Command> pendingCmd_;
    std::set<Notice> activeNotices_;
    uint64_t tick_ = 0, catalogRetry_ = 0, epgTimer_ = 0, epgReload_ = 0;
    /** Posle kraja emisije EPG se ponovo učitava (server tada daje novi raspored) – isto kao Java IptvApi. */
    static constexpr int64_t kEpgReloadAfterChangeMs = 1500;

    int64_t nextRouteId_ = 1;
    int64_t sessionId_ = 0;
    std::optional<Service> activeService_;
    std::shared_ptr<MediaRoute> activeRoute_;
    Quality globalQuality_ = Quality::Medium;

    int64_t tuneToken_ = 0;
    std::optional<Service> tuneTarget_;
    int64_t tuneRequestId_ = -1;
    std::shared_ptr<MediaRoute> tuneRoute_;
    uint64_t tuneDeadline_ = 0, tunePoll_ = 0;

    // reprodukcija (SC-03)
    Play play_ = Play::Inactive;
    int64_t playToken_ = 0;
    bool videoAvailable_ = false;
    /** Operacija koja čeka prvi kadar posle pripreme (start sesije, nastavak, Go LIVE). */
    Done pendingFirstFrame_;
    std::optional<PlaybackMode> modeAfterFirstFrame_;
    int64_t pausePts_ = -1;
    /** Reproduktivna pozicija (ključni kadar) na ili pre pozicije pauze – odatle se nastavlja. */
    int64_t pauseOffset_ = -1;
    int pauseQuality_ = -1;
    int64_t lastPts_ = -1;

    // promena kvaliteta u toku
    std::shared_ptr<MediaRoute> candidate_;
    Quality candidateQuality_ = Quality::Medium;
    int64_t qualityRequestId_ = -1;
    uint64_t qualityDeadline_ = 0, qualityPoll_ = 0;
    bool commitRequested_ = false;

    // prijem i oporavak
    uint64_t watchdog_ = 0, retryTimer_ = 0, retryPoll_ = 0, restartPoll_ = 0;
    std::shared_ptr<MediaRoute> retryRoute_;
    bool signalLost_ = false;
    int64_t recoveringSinceMs_ = 0;

    int volume_;
    bool muted_ = false;

    // niti: poslednje se prave, prve se gase (destruktor)
    IoExecutor io_{4};
    EventLoop loop_;
};

} // namespace m11
