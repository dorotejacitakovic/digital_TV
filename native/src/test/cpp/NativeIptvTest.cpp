// Nativni IPTV API (MW-01) nad simulacionim serverom (REST :8080, RTSP :8554 na hostu): katalog, promena servisa
// do prvog kadra, brzi zapping (FR-046), više uzastopnih promena kanala bez rasta broja niti, gašenje (NFR-N04).
// Player je simuliran: čita nativni bafer kao ExoPlayer i javlja prvi kadar kad stignu podaci.
#include "test.h"

#include "m11/api/NativeIptv.h"
#include "m11/platform/Http.h"
#include "m11/ts/TsPacket.h"

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <fstream>
#include <map>
#include <mutex>
#include <thread>

using namespace m11test;
using m11::Command;
using m11::NativeIptv;
using m11::Outcome;

namespace {

std::string host() { return option("server", "10.0.2.2"); }

void requireServer() {
    static int state = 0;
    if (state == 0) {
        try {
            m11::RtspClient probe("rtsp://" + host() + ":8554/ch1/low", m11::Diag::none(), 1'500);
            probe.connect();
            probe.close();
            state = 1;
        } catch (const std::exception &) {
            state = 2;
        }
    }
    if (state == 2) SKIP("simulacioni server nije dostupan na " + host());
}

int threadCount() {
    std::ifstream f("/proc/self/status");
    std::string line;
    while (std::getline(f, line))
        if (line.rfind("Threads:", 0) == 0) return std::stoi(line.substr(8));
    return -1;
}

/** Beleži događaje API-ja (nit petlje) i omogućava čekanje na ishod zahteva. */
struct Recorder : m11::ApiListener {
    std::mutex m;
    std::condition_variable cv;
    m11::StatusSnapshot status;
    std::vector<m11::Service> services;
    std::map<int64_t, Outcome> finished;
    std::vector<m11::Notice> notices;

    void onStatus(const m11::StatusSnapshot &s) override {
        std::lock_guard<std::mutex> g(m);
        status = s;
        cv.notify_all();
    }
    void onServices(const std::vector<m11::Service> &l) override {
        std::lock_guard<std::mutex> g(m);
        services = l;
        cv.notify_all();
    }
    void onOperationFinished(int64_t id, Command, Outcome o, std::optional<m11::ErrorCode>) override {
        std::lock_guard<std::mutex> g(m);
        finished[id] = o;
        cv.notify_all();
    }
    void onNotice(m11::Notice n, bool active) override {
        std::lock_guard<std::mutex> g(m);
        if (active) notices.push_back(n);
    }
    void onEpgChanged() override {}
    void onVolumeOutput(float) override {}
    m11::StreamInfoSnapshot info;
    void onStreamInfo(const m11::StreamInfoSnapshot &s) override {
        std::lock_guard<std::mutex> g(m);
        info = s;
    }
    m11::StreamInfoSnapshot streamInfo() {
        std::lock_guard<std::mutex> g(m);
        return info;
    }

    std::optional<Outcome> await(int64_t id, int ms) {
        std::unique_lock<std::mutex> lock(m);
        cv.wait_for(lock, std::chrono::milliseconds(ms), [&] { return finished.count(id) > 0; });
        auto it = finished.find(id);
        return it == finished.end() ? std::nullopt : std::optional<Outcome>(it->second);
    }

    m11::StatusSnapshot snapshot() {
        std::lock_guard<std::mutex> g(m);
        return status;
    }
};

/**
 * Simulirani player: posle prepare čita nativni bafer kao ExoPlayer, brzinom reprodukcije (PTS prati realno vreme),
 * javlja prvi kadar kad stignu podaci, poštuje pauzu i vraća PTS poslednjeg pročitanog video kadra kao prikazani.
 */
class FakePlayer : public m11::NativePlayer {
public:
    NativeIptv *api = nullptr;
    std::atomic<int> prepares{0};

    FakePlayer() : worker_([this] { run(); }) {}
    ~FakePlayer() override {
        {
            std::lock_guard<std::mutex> g(m_);
            quit_ = true;
        }
        cv_.notify_all();
        worker_.join();
    }

    void prepare(int64_t token, int64_t readerId, int64_t, bool play) override {
        prepares++;
        std::lock_guard<std::mutex> g(m_);
        job_ = {token, readerId};
        generation_++;
        paused_ = !play;
        pts_ = -1; // kao ExoPlayerAdapter.prepare: prikazana pozicija nove pripreme još nije poznata
        cv_.notify_all();
    }
    void play() override { paused_ = false; }
    void pause() override { paused_ = true; }
    void stop() override {
        std::lock_guard<std::mutex> g(m_);
        generation_++;
        job_.reset();
        pts_ = -1;
    }
    int64_t currentPts() override { return pts_; }

private:
    bool current(uint64_t gen) {
        std::lock_guard<std::mutex> g(m_);
        return !quit_ && gen == generation_;
    }

    void run() {
        std::vector<uint8_t> buf(188 * 64);
        while (true) {
            std::pair<int64_t, int64_t> job;
            uint64_t gen;
            {
                std::unique_lock<std::mutex> lock(m_);
                cv_.wait(lock, [&] { return quit_ || job_.has_value(); });
                if (quit_) return;
                job = *job_;
                job_.reset();
                gen = generation_;
            }
            bool first = true;
            int64_t startPts = -1;
            auto startWall = std::chrono::steady_clock::now();
            while (current(gen)) {
                if (paused_) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(20));
                    startPts = -1; // posle pauze tempo kreće iznova
                    continue;
                }
                int64_t ahead = startPts < 0 ? 0 : (pts_ - startPts) / 90
                        - std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - startWall).count();
                if (ahead > 300) { // ne čita brže od reprodukcije
                    std::this_thread::sleep_for(std::chrono::milliseconds(20));
                    continue;
                }
                int n = api->read(job.second, buf.data(), int(buf.size()), 200);
                if (n == m11::TimeshiftBuffer::kReadExpired) {
                    if (current(gen)) api->onReadExpired(job.first);
                    break;
                }
                if (n < 0) break; // čitač zatvoren
                for (int o = 0; o + 188 <= n; o += 188) {
                    int64_t p = m11::ts::videoPesPts(buf.data(), o);
                    if (p < 0) continue;
                    pts_ = p;
                    if (startPts < 0) {
                        startPts = p;
                        startWall = std::chrono::steady_clock::now();
                    }
                }
                if (n > 0 && first && pts_ >= 0) {
                    first = false;
                    if (current(gen)) api->onFirstFrame(job.first);
                }
            }
        }
    }

    std::mutex m_;
    std::condition_variable cv_;
    std::optional<std::pair<int64_t, int64_t>> job_;
    uint64_t generation_ = 0;
    bool quit_ = false;
    std::atomic<bool> paused_{false};
    std::atomic<int64_t> pts_{-1};
    std::thread worker_;
};

struct Fixture {
    Recorder rec;
    std::unique_ptr<NativeIptv> api;
    FakePlayer player; // uništava se prvi (čeka svoju nit), pa tek onda API

    explicit Fixture(int64_t bufferCapacityMs = 60'000) {
        m11::NativeConfig cfg;
        cfg.restBaseUrl = "http://" + host() + ":8080";
        cfg.bufferCapacityMs = bufferCapacityMs;
        m11::Diag &diag = option("verbose", "0") == "1" ? m11::Diag::stdoutDiag() : m11::Diag::none();
        api = std::make_unique<NativeIptv>(cfg, rec, player, diag, m11::Clock::system());
        player.api = api.get();
    }
    ~Fixture() {
        api->release();
        player.api = nullptr;
    }

    void ready() {
        m11::Ack a = api->initialize();
        CHECK(a.ok());
        CHECK_MSG(rec.await(a.requestId, 6'000) == Outcome::Success, "katalog učitan sa REST-a");
    }

    Outcome commandAndWait(m11::Ack a, const char *what) {
        CHECK_MSG(a.ok(), what << " prihvaćen (greška " << int(a.error) << ")");
        auto o = rec.await(a.requestId, 6'000);
        CHECK_MSG(o.has_value(), what << " završen u roku");
        return *o;
    }

    Outcome tuneAndWait(const std::string &id) {
        m11::Ack a = api->tune(id);
        CHECK_MSG(a.ok(), "tune " << id << " prihvaćen");
        auto o = rec.await(a.requestId, 10'000);
        CHECK_MSG(o.has_value(), "tune " << id << " završen u roku");
        return *o;
    }
};

} // namespace

TEST(api_initializeLoadsCatalogFromRest) {
    requireServer();
    Fixture f;
    f.ready();
    std::lock_guard<std::mutex> g(f.rec.m);
    CHECK(f.rec.services.size() >= 3);
    CHECK_EQ(f.rec.services[0].number, 1); // sortirano po broju (FR-006.02)
    CHECK_EQ(f.rec.services[0].id, std::string("ch1"));
    CHECK_EQ(f.rec.services[0].programNumber, 101);
    CHECK(f.rec.services[0].locator(m11::Quality::Medium).find("/ch1/medium") != std::string::npos);
}

TEST(api_tuneReachesLiveWithFirstFrame) {
    requireServer();
    Fixture f;
    f.ready();
    auto start = std::chrono::steady_clock::now();
    CHECK(f.tuneAndWait("ch1") == Outcome::Success);
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
    m11::StatusSnapshot s = f.rec.snapshot();
    CHECK_EQ(s.serviceId, std::string("ch1"));
    CHECK_EQ(s.mode, int(m11::PlaybackMode::Live));
    CHECK(s.videoAvailable);
    CHECK(!s.tuning);
    CHECK_EQ(s.playingQuality, int(m11::Quality::Medium)); // podrazumevani kvalitet (t. 19)
    CHECK_MSG(ms <= 3'000, "NFR-N01: prva slika za ≤ 3 s, izmereno " << ms << " ms");
}

TEST(api_rapidZappingEndsOnLastRequest) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.tuneAndWait("ch1") == Outcome::Success);
    // očekivani kanal posle tri koraka napred – iz kataloga, nezavisno od broja kanala (3 test kanala ili 8 iz videa)
    std::string expected = "ch1";
    for (int i = 0; i < 3; i++) expected = f.api->adjacentServiceId(expected, +1);
    m11::Ack a = f.api->zap(+1), b = f.api->zap(+1), c = f.api->zap(+1); // tri brza zappinga (FR-046.02/03)
    CHECK(a.ok() && b.ok() && c.ok());
    CHECK(f.rec.await(a.requestId, 2'000) == Outcome::Cancelled);
    CHECK(f.rec.await(b.requestId, 2'000) == Outcome::Cancelled);
    CHECK(f.rec.await(c.requestId, 10'000) == Outcome::Success);
    CHECK_EQ(f.rec.snapshot().serviceId, expected); // završava na poslednjem zahtevu
}

TEST(api_manyChannelChangesDoNotLeakThreads) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.tuneAndWait("ch1") == Outcome::Success);
    std::this_thread::sleep_for(std::chrono::milliseconds(500));
    int before = threadCount();
    const char *order[] = {"ch2", "ch3", "ch1"};
    for (int i = 0; i < 15; i++) {
        std::string id = order[i % 3];
        CHECK_MSG(f.tuneAndWait(id) == Outcome::Success, "promena kanala " << (i + 1) << " na " << id);
        CHECK_EQ(f.rec.snapshot().serviceId, id);
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(1'000)); // stare rute se zatvaraju u pozadini
    int after = threadCount();
    CHECK_MSG(after <= before + 1, "NFR-N04: broj niti posle 15 promena kanala " << before << " → " << after);
}

TEST(api_epgLoadedAfterCatalogAndRefreshRules) {
    requireServer();
    Fixture f;
    f.ready();
    m11::NowNext nn;
    for (int i = 0; i < 60 && !nn.now; i++) { // EPG se učitava posle kataloga
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        nn = f.api->getNowNext("ch1");
    }
    CHECK_MSG(nn.now.has_value(), "tekuća emisija ch1 (FR-022.01)");
    CHECK(nn.next.has_value());
    CHECK(nn.now->endUtcMs <= nn.next->startUtcMs);
    CHECK(!nn.stale);
    int64_t now = m11::Clock::system().nowUtcMs();
    for (const char *svc : {"ch1", "ch2", "ch3"}) {
        auto l = f.api->getEpg(svc, now - 3'600'000, now + 24 * 3'600'000);
        // bar tekuća i sledeća emisija (broj emisija zavisi od kataloga: test kanali ili EPG katalog sa videima)
        CHECK_MSG(l.size() >= 2, svc << ": raspored (" << l.size() << " emisija)");
        for (size_t i = 1; i < l.size(); i++) CHECK(l[i - 1].startUtcMs <= l[i].startUtcMs); // FR-020.05
        for (const auto &e : l) {
            CHECK_EQ(e.serviceId, std::string(svc)); // FR-020.02
            CHECK_MSG(e.description && !e.description->empty(), "opis emisije " << e.id); // FR-005.05
        }
    }
    CHECK_MSG(f.api->ensureEpgFresh().error == m11::ErrorCode::InvalidState, "sveži podaci se ne osvežavaju (t. 12)");
    m11::Ack r = f.api->refreshEpg();
    CHECK(r.ok());
    CHECK(f.rec.await(r.requestId, 6'000) == Outcome::Success);
    m11::Ack s = f.api->refreshServices();
    CHECK(s.ok());
    CHECK(f.rec.await(s.requestId, 6'000) == Outcome::Success);
}

TEST(api_pauseResumeDelayedAndGoLive) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.tuneAndWait("ch1") == Outcome::Success);
    std::this_thread::sleep_for(std::chrono::milliseconds(2'000));
    CHECK(f.commandAndWait(f.api->pause(), "pauza") == Outcome::Success);
    CHECK_EQ(f.rec.snapshot().mode, int(m11::PlaybackMode::Paused));
    std::this_thread::sleep_for(std::chrono::milliseconds(3'500)); // upis teče i u pauzi (FR-024.02)
    m11::StatusSnapshot p = f.rec.snapshot();
    // status se objavljuje jednom u sekundi, pa snimak može kasniti do ~1 s za stvarnim zaostatkom
    CHECK_MSG(p.lagMs >= 2'500, "zaostatak u pauzi raste (FR-029.03): " << p.lagMs << " ms");
    CHECK(!p.atLive);
    CHECK(f.commandAndWait(f.api->resume(), "nastavak") == Outcome::Success);
    m11::StatusSnapshot d = f.rec.snapshot();
    CHECK_EQ(d.mode, int(m11::PlaybackMode::Delayed)); // FR-025.03
    CHECK_MSG(d.lagMs >= 2'500 && d.lagMs <= 6'000, "nastavak od mesta pauze: zaostatak " << d.lagMs << " ms");
    std::this_thread::sleep_for(std::chrono::milliseconds(1'500));
    CHECK_EQ(f.rec.snapshot().mode, int(m11::PlaybackMode::Delayed)); // zaostatak ostaje (bez sustizanja)
    CHECK(f.commandAndWait(f.api->goLive(), "Go LIVE") == Outcome::Success);
    m11::StatusSnapshot l = f.rec.snapshot();
    CHECK_EQ(l.mode, int(m11::PlaybackMode::Live)); // FR-027
    CHECK_MSG(l.lagMs <= 2'000 && l.atLive, "posle Go LIVE zaostatak " << l.lagMs << " ms");
    CHECK_EQ(l.serviceId, std::string("ch1")); // ista sesija (FR-027.03)
}

TEST(api_resumeAfterOverwrittenPauseStartsFromOldest) {
    requireServer();
    Fixture f(4'000); // mali bafer da se pozicija pauze brzo prepiše
    f.ready();
    CHECK(f.tuneAndWait("ch2") == Outcome::Success);
    std::this_thread::sleep_for(std::chrono::milliseconds(1'000));
    CHECK(f.commandAndWait(f.api->pause(), "pauza") == Outcome::Success);
    std::this_thread::sleep_for(std::chrono::milliseconds(6'500)); // > kapacitet bafera
    CHECK(f.commandAndWait(f.api->resume(), "nastavak") == Outcome::Success); // FR-026.02
    CHECK_EQ(f.rec.snapshot().mode, int(m11::PlaybackMode::Delayed));
    std::lock_guard<std::mutex> g(f.rec.m);
    bool expired = false;
    for (auto n : f.rec.notices) expired |= n == m11::Notice::PausePositionExpired;
    CHECK_MSG(expired, "obaveštenje o prepisanoj poziciji pauze (FR-026.03)");
}

TEST(api_localCommandsRejectedWhenNotAllowed) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.api->pause().error == m11::ErrorCode::InvalidState); // nema aktivnog servisa
    CHECK(f.tuneAndWait("ch1") == Outcome::Success);
    CHECK(f.api->resume().error == m11::ErrorCode::InvalidState); // nije u pauzi (FR-025.01)
    CHECK(f.api->goLive().error == m11::ErrorCode::InvalidState); // već LIVE (FR-027.01)
    m11::Ack t = f.api->tune("ch2");
    CHECK(f.api->pause().error == m11::ErrorCode::Busy); // tokom promene kanala (P3, FR-046.05)
    CHECK(f.rec.await(t.requestId, 10'000) == Outcome::Success);
    std::lock_guard<std::mutex> g(f.rec.m);
    bool wait = false;
    for (auto n : f.rec.notices) wait |= n == m11::Notice::WaitForChannelChange;
    CHECK(wait);
}

TEST(api_volumeStepUnmutesLikeJava) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.api->toggleMute().ok());
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    CHECK(f.rec.snapshot().muted);
    CHECK(f.api->volumeStep(+1).ok()); // „+“ tokom mute-a uključuje zvuk (t. 21)
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    CHECK(!f.rec.snapshot().muted);
    CHECK_EQ(f.rec.snapshot().volume, 55);
}

TEST(api_qualitySwitchIsSeamlessAndConfirmed) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.tuneAndWait("ch2") == Outcome::Success);
    std::this_thread::sleep_for(std::chrono::milliseconds(1'500));
    int64_t session = f.rec.snapshot().sessionId;
    m11::Ack q = f.api->setQuality(m11::Quality::High);
    CHECK(q.ok());
    std::this_thread::sleep_for(std::chrono::milliseconds(50));
    CHECK_EQ(f.rec.snapshot().pendingQuality, int(m11::Quality::High)); // „→ HIGH (u toku)“ (t. 15)
    auto start = std::chrono::steady_clock::now();
    CHECK(f.rec.await(q.requestId, 7'000) == Outcome::Success);
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
    CHECK_MSG(ms <= 5'000, "promena kvaliteta u roku od 5 s: " << ms << " ms");
    m11::StatusSnapshot s = f.rec.snapshot();
    CHECK_EQ(s.selectedQuality, int(m11::Quality::High)); // FR-035.02
    CHECK_EQ(s.pendingQuality, -1);
    CHECK_EQ(s.sessionId, session); // ista sesija, bafer se ne briše (FR-032)
    for (int i = 0; i < 40 && f.rec.snapshot().playingQuality != int(m11::Quality::High); i++) {
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
    }
    CHECK_MSG(f.rec.snapshot().playingQuality == int(m11::Quality::High), "prikazani kvalitet prati granicu (FR-034)");
    // sadržaj bafera preko granice LOW/MEDIUM → HIGH: video PTS raste tačno za jedan kadar (FR-032.05)
    auto segs = f.api->buffer().segments();
    CHECK(segs.size() >= 2 && segs.back()->quality == m11::Quality::High);
    auto r = f.api->buffer().openReader(f.api->buffer().window().oldestOffset);
    CHECK(r != nullptr);
    std::vector<uint8_t> buf(65536);
    int64_t prev = -1, frames = 0;
    int n;
    while ((n = f.api->buffer().read(*r, buf.data(), 0, int(buf.size()), 0)) > 0) {
        for (int o = 0; o + 188 <= n; o += 188) {
            int64_t p = m11::ts::videoPesPts(buf.data(), o);
            if (p < 0) continue;
            if (prev >= 0) CHECK_MSG(p - prev == 3600, "kadar " << frames << ": " << prev << " → " << p);
            prev = p;
            frames++;
        }
    }
    CHECK(frames > 50);
    CHECK(f.api->setQuality(m11::Quality::High).ok()); // isti kvalitet: odmah uspeh (FR-031.06)
}

TEST(api_qualityOnlyInLive) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.tuneAndWait("ch1") == Outcome::Success);
    CHECK(f.commandAndWait(f.api->pause(), "pauza") == Outcome::Success);
    CHECK(f.api->setQuality(m11::Quality::Low).error == m11::ErrorCode::InvalidState); // FR-033.01
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    std::lock_guard<std::mutex> g(f.rec.m);
    CHECK(!f.rec.notices.empty() && f.rec.notices.back() == m11::Notice::QualityOnlyInLive);
}

TEST(api_outageShowsNoSignalAndRecoversAutomatically) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.tuneAndWait("ch3") == Outcome::Success);
    std::this_thread::sleep_for(std::chrono::milliseconds(1'000));
    int64_t session = f.rec.snapshot().sessionId;
    try {
        m11::httpGet("http://" + host() + ":8555/admin/outage?channel=ch3&seconds=4", 2'000);
    } catch (const std::exception &) {
        // admin odgovara tekstom; dovoljno je da je zahtev stigao
    }
    bool lost = false;
    for (int i = 0; i < 80 && !lost; i++) { // ~3 s bez paketa (FR-044.01)
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        lost = f.rec.snapshot().signalLost;
    }
    CHECK_MSG(lost, "prekid prijema prijavljen");
    {
        std::lock_guard<std::mutex> g(f.rec.m);
        bool noSignal = false;
        for (auto n : f.rec.notices) noSignal |= n == m11::Notice::NoSignal;
        CHECK(noSignal);
    }
    CHECK(f.api->goLive().error != m11::ErrorCode::InvalidService); // odbijanje bez pada tokom prekida
    bool back = false;
    for (int i = 0; i < 150 && !back; i++) { // pokušaji na 2 s (t. 18)
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        back = !f.rec.snapshot().signalLost;
    }
    CHECK_MSG(back, "prijem automatski obnovljen (FR-045)");
    m11::StatusSnapshot s = f.rec.snapshot();
    CHECK_EQ(s.sessionId, session); // ista sesija, bafer sačuvan (FR-045.01)
    CHECK_EQ(s.serviceId, std::string("ch3"));
    std::this_thread::sleep_for(std::chrono::milliseconds(1'500));
    CHECK(f.rec.snapshot().videoAvailable);
}

TEST(api_streamInfoFromOwnPsiParser) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.tuneAndWait("ch2") == Outcome::Success);
    m11::StreamInfoSnapshot si;
    for (int i = 0; i < 50 && si.psiState != m11::PsiState::Received; i++) {
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        si = f.rec.streamInfo();
    }
    CHECK_MSG(si.psiState == m11::PsiState::Received, "PAT/PMT primljeni (FR-041)");
    CHECK_EQ(si.serviceId, std::string("ch2"));
    CHECK(si.pat && si.pat->pmtPidOf(102) == 0x1000); // HLR-038
    CHECK(si.pmt && si.pmt->programNumber == 102 && si.pmt->pcrPid == 0x100); // HLR-039, FR-040.02
    CHECK_EQ(si.pmt->streams.size(), size_t(2));
    CHECK_EQ(si.pmt->streams[0].streamType, 0x1B);
    CHECK_EQ(si.pmt->streams[1].streamType, 0x0F);
    CHECK_EQ(si.expectedProgramNumber, 102); // ugovor identiteta REST ↔ PMT (FR-040.03)
    CHECK_EQ(si.crcErrors, 0);
    // snimak se objavljuje jednom u sekundi, a protok se računa tek posle prve sekunde prijema
    for (int i = 0; i < 40 && f.rec.streamInfo().bitrateBps == 0; i++) {
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
    }
    si = f.rec.streamInfo();
    CHECK_MSG(si.rtpPackets > 100 && si.rtpLost == 0 && si.bitrateBps > 0,
              "RTP " << si.rtpPackets << ", izgubljeno " << si.rtpLost << ", " << si.bitrateBps << " b/s");
    CHECK(si.bufferedMs > 0 && si.bufferCapacityMs == 60'000);
    // promena kvaliteta: nova ruta → novi parser, podaci se ponovo primaju (FR-040.04/05)
    CHECK(f.commandAndWait(f.api->setQuality(m11::Quality::Low), "kvalitet") == Outcome::Success);
    for (int i = 0; i < 50; i++) {
        si = f.rec.streamInfo();
        if (si.quality == m11::Quality::Low && si.psiState == m11::PsiState::Received) break;
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
    }
    CHECK(si.quality == m11::Quality::Low && si.psiState == m11::PsiState::Received);
    f.api->endTvSession();
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    CHECK(f.rec.streamInfo().serviceId.empty()); // nema aktivnog toka
}

TEST(api_unknownServiceIsRejected) {
    requireServer();
    Fixture f;
    f.ready();
    CHECK(f.api->tune("ch9").error == m11::ErrorCode::InvalidService);
    CHECK(f.api->tuneNumber(9).error == m11::ErrorCode::InvalidService); // FR-042
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    std::lock_guard<std::mutex> g(f.rec.m);
    CHECK(!f.rec.notices.empty() && f.rec.notices.back() == m11::Notice::InvalidNumber);
}

TEST(api_endTvSessionAndReleaseStopAllThreads) {
    requireServer();
    int baseline = threadCount();
    {
        Fixture f;
        f.ready();
        CHECK(f.tuneAndWait("ch2") == Outcome::Success);
        f.api->endTvSession();
        std::this_thread::sleep_for(std::chrono::milliseconds(200));
        CHECK_EQ(f.rec.snapshot().serviceId, std::string());
        CHECK(!f.rec.snapshot().videoAvailable);
        CHECK(f.tuneAndWait("ch3") == Outcome::Success); // posle kraja TV sesije API radi dalje
    } // release + destruktori: petlja, I/O niti, nit čitanja RTSP-a, player
    std::this_thread::sleep_for(std::chrono::milliseconds(300));
    CHECK_MSG(threadCount() == baseline, "NFR-N04: sve niti zaustavljene: " << baseline << " → " << threadCount());
}
