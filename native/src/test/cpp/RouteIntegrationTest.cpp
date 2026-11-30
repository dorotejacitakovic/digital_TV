// Integracija nativnog jezgra sa simulacionim serverom (SRV-02) koji radi na Windows hostu:
// RTSP (MW-06) → RTP (MW-07) → bafer (MW-08) i PSI parser (MW-11). C++ port CoreServerIntegrationTest.
// Server: --server HOST (podrazumevano 10.0.2.2 iz emulatora), RTSP 8554, admin 8555. Ako server ne radi,
// testovi se preskaču (SKIP). Prekid toka se simulira samo na kanalu ch3, da ne smeta gledanju kanala 1.
#include "SynthTs.h"
#include "test.h"

#include "m11/buffer/TimeshiftBuffer.h"
#include "m11/session/MediaRoute.h"
#include "m11/ts/PsiParser.h"
#include "m11/ts/TsPacket.h"

#include <atomic>
#include <chrono>
#include <memory>
#include <thread>

#include <netdb.h>
#include <sys/socket.h>
#include <unistd.h>

using namespace m11test;
using m11::MediaRoute;
using m11::Quality;
using m11::RtspClient;
using m11::RtspException;
using m11::TimeshiftBuffer;

namespace {

std::string host() { return option("server", "10.0.2.2"); }

void sleepMs(int ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); }

/** HTTP GET bez spoljnih biblioteka; vraća telo odgovora ili prazan string. */
std::string httpGet(const std::string &h, int port, const std::string &path) {
    addrinfo hints{};
    hints.ai_socktype = SOCK_STREAM;
    addrinfo *res = nullptr;
    if (::getaddrinfo(h.c_str(), std::to_string(port).c_str(), &hints, &res) != 0 || !res) return "";
    int fd = ::socket(res->ai_family, res->ai_socktype, res->ai_protocol);
    timeval tv{2, 0};
    ::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
    ::setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);
    std::string out;
    if (fd >= 0 && ::connect(fd, res->ai_addr, res->ai_addrlen) == 0) {
        std::string req = "GET " + path + " HTTP/1.0\r\nHost: " + h + "\r\n\r\n";
        ::send(fd, req.data(), req.size(), MSG_NOSIGNAL);
        char buf[4096];
        ssize_t n;
        while ((n = ::recv(fd, buf, sizeof buf, 0)) > 0) out.append(buf, size_t(n));
    }
    if (fd >= 0) ::close(fd);
    ::freeaddrinfo(res);
    size_t body = out.find("\r\n\r\n");
    return body == std::string::npos ? "" : out.substr(body + 4);
}

void requireServer() {
    static int state = 0; // 0 = nepoznato, 1 = radi, 2 = ne radi
    if (state == 0) {
        try {
            RtspClient probe("rtsp://" + host() + ":8554/ch1/low", m11::Diag::none(), 1'500);
            probe.connect();
            probe.close();
            state = 1;
        } catch (const std::exception &) {
            state = 2;
        }
    }
    if (state == 2) SKIP("simulacioni server nije dostupan na " + host() + ":8554 (tools\\start-servers.ps1)");
}

std::unique_ptr<MediaRoute> route(int64_t id, const std::string &ch, Quality q) {
    std::string name = m11::qualityName(q);
    for (char &c : name) c = char(c + 32);
    return std::make_unique<MediaRoute>(id, ch, q, "rtsp://" + host() + ":8554/" + ch + "/" + name,
                                        m11::Clock::system(), m11::Diag::none(), 3'000, 3'000);
}

std::vector<int64_t> videoPts(const Bytes &ts) {
    std::vector<int64_t> l;
    for (size_t o = 0; o + m11::ts::kPacketSize <= ts.size(); o += m11::ts::kPacketSize) {
        int64_t p = m11::ts::videoPesPts(ts.data(), int(o));
        if (p >= 0) l.push_back(p);
    }
    return l;
}

Bytes readAll(TimeshiftBuffer &b, int64_t from) {
    auto r = b.openReader(from);
    Bytes out;
    if (!r) return out;
    std::vector<uint8_t> buf(65536);
    int n;
    while ((n = b.read(*r, buf.data(), 0, int(buf.size()), 0)) > 0) out.insert(out.end(), buf.data(), buf.data() + n);
    return out;
}

struct PsiRecorder : m11::ts::PsiParser::Listener {
    std::mutex m;
    std::shared_ptr<const m11::ts::PatTable> pat;
    std::shared_ptr<const m11::ts::PmtTable> pmt;
    void onPat(const std::shared_ptr<const m11::ts::PatTable> &p) override {
        std::lock_guard<std::mutex> g(m);
        pat = p;
    }
    void onPmt(const std::shared_ptr<const m11::ts::PmtTable> &p) override {
        std::lock_guard<std::mutex> g(m);
        pmt = p;
    }
};

} // namespace

TEST(route_rtspTcpRouteFeedsBufferAndOwnPsiParser) {
    requireServer();
    TimeshiftBuffer buffer(60'000, int64_t(256) << 20, m11::Diag::none());
    PsiRecorder rec;
    m11::ts::PsiParser parser(rec);
    parser.setExpectedProgram(101);
    m11::FunctionTsSink psiBranch([&](int64_t, const uint8_t *ts, int off, int len) { parser.feed(ts, off, len); });
    auto r = route(1, "ch1", Quality::Low);
    buffer.reset(1, 1, Quality::Low);
    r->addSink(&buffer);
    r->addSink(&psiBranch); // metadata grana
    r->open(RtspClient::Transport::TcpInterleaved);
    sleepMs(2'500);
    m11::RtpStats st = r->receiver().stats();
    r->close(); // posle zatvaranja niko više ne piše u parser
    CHECK_MSG(st.bitrateBps > 0, "protok rute: " << st.toString());
    std::lock_guard<std::mutex> g(rec.m);
    CHECK_MSG(rec.pat != nullptr, "PAT parsiran iz primljenog toka (HLR-038)");
    CHECK_EQ(rec.pat->pmtPidOf(101), 0x1000);
    CHECK_MSG(rec.pmt != nullptr, "PMT parsiran (HLR-039)");
    CHECK_EQ(rec.pmt->programNumber, 101); // FR-040.02
    CHECK_EQ(rec.pmt->pcrPid, 0x100);
    CHECK_EQ(rec.pmt->streams.at(0).streamType, 0x1B);
    CHECK_EQ(rec.pmt->streams.at(1).streamType, 0x0F);
    CHECK_EQ(parser.crcErrors(), 0);
    CHECK_EQ(r->receiver().stats().lostPackets, int64_t(0));
    CHECK_MSG(buffer.window().availableMs() >= 1'000, "bafer se puni: " << buffer.window().availableMs() << " ms");
    CHECK_MSG(buffer.lagMs(buffer.newestPlayable()) <= 1'200, "najnovija reproduktivna pozicija blizu LIVE");
}

TEST(route_qualitySwitchLowToHighIsSeamlessInBuffer) {
    requireServer();
    TimeshiftBuffer buffer(60'000, int64_t(256) << 20, m11::Diag::none());
    std::atomic<bool> boundary{false};
    buffer.setListener([&](int64_t, Quality, int64_t) { boundary = true; });
    auto low = route(1, "ch2", Quality::Low);
    buffer.reset(1, 1, Quality::Low);
    low->addSink(&buffer);
    low->open(RtspClient::Transport::TcpInterleaved);
    sleepMs(2'000);
    // make-before-break: kandidat HIGH dok LOW i dalje puni bafer
    auto high = route(2, "ch2", Quality::High);
    buffer.beginCandidate(2, Quality::High);
    high->addSink(&buffer);
    high->open(RtspClient::Transport::TcpInterleaved);
    for (int i = 0; i < 80 && !buffer.candidateReady(); i++) sleepMs(50);
    CHECK_MSG(buffer.candidateReady(), "kandidat spreman (FR-031.04): " << buffer.debugState());
    CHECK(buffer.requestCommit());
    for (int i = 0; i < 60 && !boundary; i++) sleepMs(50);
    CHECK_MSG(boundary, "granica G upisana");
    low->close(); // stara ruta se zatvara tek posle potvrde
    sleepMs(1'500);
    high->close();
    auto segs = buffer.segments();
    CHECK_EQ(segs.size(), size_t(2));
    CHECK(segs[0]->quality == Quality::Low);
    CHECK(segs[1]->quality == Quality::High);
    std::vector<int64_t> pts = videoPts(readAll(buffer, buffer.window().oldestOffset));
    CHECK(pts.size() > 60);
    for (size_t i = 1; i < pts.size(); i++) {
        CHECK_MSG(pts[i] - pts[i - 1] == 3600, "FR-032.05: bez preskoka i ponavljanja kadra (kadar " << i << ")");
    }
}

TEST(route_outageIsDetectedAndRecoveryReported) {
    requireServer();
    auto r = route(1, "ch3", Quality::Low);
    std::atomic<int> lost{0}, restored{0};
    r->receiver().setListener([&](int64_t) { lost++; }, [&](int64_t) { restored++; });
    r->open(RtspClient::Transport::TcpInterleaved);
    std::atomic<bool> run{true};
    std::thread timer([&] {
        while (run) {
            r->receiver().checkTimeout();
            sleepMs(250);
        }
    });
    sleepMs(800);
    httpGet(host(), 8555, "/admin/outage?channel=ch3&seconds=4");
    for (int i = 0; i < 100 && lost == 0; i++) sleepMs(50);
    bool wasLost = lost > 0;
    for (int i = 0; i < 120 && restored == 0; i++) sleepMs(50);
    run = false;
    timer.join();
    int64_t gap = r->receiver().stats().lostPackets;
    r->close();
    CHECK_MSG(wasLost, "FR-044.01: prekid prijavljen posle ~3 s bez paketa");
    CHECK_MSG(restored > 0, "FR-045: prijem obnovljen");
    CHECK_MSG(gap > 0, "rupa u RTP sequence broju je izbrojana");
}

TEST(route_unknownLocatorFailsWithoutHanging) {
    requireServer();
    MediaRoute unknown(9, "ch9", Quality::Low, "rtsp://" + host() + ":8554/ch9/low", m11::Clock::system(),
                       m11::Diag::none(), 2'000, 3'000);
    int status = 0;
    try {
        unknown.open(RtspClient::Transport::TcpInterleaved);
    } catch (const RtspException &e) {
        status = e.status;
    }
    CHECK_EQ(status, 404);
    MediaRoute dead(10, "ch1", Quality::Low, "rtsp://" + host() + ":1/ch1/low", m11::Clock::system(),
                    m11::Diag::none(), 1'000, 3'000);
    bool threw = false;
    auto start = std::chrono::steady_clock::now();
    try {
        dead.open(RtspClient::Transport::TcpInterleaved);
    } catch (const RtspException &) {
        threw = true;
    }
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
    CHECK_MSG(threw, "server nedostupan");
    CHECK_MSG(ms < 3'000, "neuspeh bez visenja: " << ms << " ms");
}

TEST(route_closeSendsTeardownAndServerForgetsSession) {
    requireServer();
    auto r = route(1, "ch1", Quality::Medium);
    r->open(RtspClient::Transport::TcpInterleaved);
    std::string session = r->rtsp().session();
    CHECK(!session.empty());
    sleepMs(500);
    CHECK_MSG(httpGet(host(), 8555, "/admin/sessions").find(session) != std::string::npos, "sesija je aktivna");
    r->close(); // FR-007.08, NFR-N04: TEARDOWN, nit čitanja zaustavljena
    sleepMs(300);
    CHECK_MSG(httpGet(host(), 8555, "/admin/sessions").find(session) == std::string::npos, "server je zaboravio sesiju");
}
