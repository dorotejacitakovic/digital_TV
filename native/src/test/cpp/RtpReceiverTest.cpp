// MW-07 RTP Receiver bez servera: zaglavlje (RFC 3550), PT 33, redosled, gubici, prekid i obnova prijema,
// UDP put kroz lokalnu petlju (127.0.0.1) na uređaju.
#include "SynthTs.h"
#include "test.h"

#include "m11/rtp/RtpReceiver.h"
#include "m11/rtp/UdpRtpSource.h"
#include "m11/ts/TsPacket.h"

#include <atomic>
#include <chrono>
#include <thread>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

using namespace m11test;
using m11::RtpReceiver;

namespace {

class FakeClock final : public m11::Clock {
public:
    std::atomic<int64_t> t{1'000'000};
    int64_t nowUtcMs() const override { return t; }
    int64_t monotonicMs() const override { return t; }
};

Bytes rtp(int seq, uint32_t ssrc, int pt, const Bytes &payload) {
    Bytes p(12);
    p[0] = 0x80;
    p[1] = uint8_t(pt);
    p[2] = uint8_t(seq >> 8);
    p[3] = uint8_t(seq);
    p[8] = uint8_t(ssrc >> 24);
    p[9] = uint8_t(ssrc >> 16);
    p[10] = uint8_t(ssrc >> 8);
    p[11] = uint8_t(ssrc);
    append(p, payload);
    return p;
}

/** 7 TS paketa (kao server) iz sintetičkog toka. */
Bytes sevenPackets(SynthTs &s, int64_t frame) { return s.videoFrame(90'000 + frame * 3600, frame % 25 == 0, 7); }

struct CountingSink : m11::TsSink {
    std::atomic<int64_t> bytes{0};
    void onTs(int64_t, const uint8_t *, int, int len) override { bytes += len; }
};

} // namespace

TEST(rtp_extractsTsAndCountsLostPackets) {
    FakeClock clock;
    RtpReceiver r(1, clock, m11::Diag::none(), 3'000);
    CountingSink sink;
    r.addSink(&sink);
    SynthTs s;
    for (int seq : {10, 11, 12, 15, 16}) { // 13 i 14 nedostaju
        Bytes p = rtp(seq, 0x1234, 33, sevenPackets(s, seq));
        r.onRtpPacket(p.data(), 0, int(p.size()));
    }
    m11::RtpStats st = r.stats();
    CHECK_EQ(st.rtpPackets, int64_t(5));
    CHECK_EQ(st.tsPackets, int64_t(35));
    CHECK_EQ(st.lostPackets, int64_t(2));
    CHECK_EQ(sink.bytes.load(), int64_t(35 * m11::ts::kPacketSize)); // FR-007.04
}

TEST(rtp_rejectsWrongPayloadTypeAndMalformed) {
    FakeClock clock;
    RtpReceiver r(1, clock, m11::Diag::none(), 3'000);
    CountingSink sink;
    r.addSink(&sink);
    SynthTs s;
    Bytes wrongPt = rtp(1, 1, 96, sevenPackets(s, 0));
    r.onRtpPacket(wrongPt.data(), 0, int(wrongPt.size()));
    Bytes tooShort = rtp(2, 1, 33, Bytes(20, 0x47));
    r.onRtpPacket(tooShort.data(), 0, int(tooShort.size()));
    Bytes badVersion = rtp(3, 1, 33, sevenPackets(s, 1));
    badVersion[0] = 0x40;
    r.onRtpPacket(badVersion.data(), 0, int(badVersion.size()));
    CHECK_EQ(r.stats().malformed, int64_t(3));
    CHECK_EQ(sink.bytes.load(), int64_t(0));
}

TEST(rtp_duplicateAndNewSsrc) {
    FakeClock clock;
    RtpReceiver r(1, clock, m11::Diag::none(), 3'000);
    SynthTs s;
    Bytes a = rtp(100, 7, 33, sevenPackets(s, 0));
    r.onRtpPacket(a.data(), 0, int(a.size()));
    r.onRtpPacket(a.data(), 0, int(a.size())); // duplikat
    CHECK_EQ(r.stats().duplicateOrLate, int64_t(1));
    Bytes b = rtp(5, 8, 33, sevenPackets(s, 1)); // nova RTSP sesija: redosled kreće iznova
    r.onRtpPacket(b.data(), 0, int(b.size()));
    CHECK_EQ(r.stats().lostPackets, int64_t(0));
    CHECK_EQ(r.stats().rtpPackets, int64_t(2));
}

TEST(rtp_lossAfterTimeoutAndRestore) {
    FakeClock clock;
    RtpReceiver r(4, clock, m11::Diag::none(), 3'000);
    int lost = 0, restored = 0;
    r.setListener([&](int64_t) { lost++; }, [&](int64_t) { restored++; });
    r.start();
    SynthTs s;
    Bytes p = rtp(1, 1, 33, sevenPackets(s, 0));
    r.onRtpPacket(p.data(), 0, int(p.size()));
    clock.t += 2'900;
    r.checkTimeout();
    CHECK_EQ(lost, 0);
    clock.t += 200; // 3,1 s bez paketa (FR-044.01, rok 3 s)
    r.checkTimeout();
    CHECK_EQ(lost, 1);
    CHECK(r.isLost());
    CHECK(!r.stats().receiving);
    r.checkTimeout(); // prijavljuje se jednom
    CHECK_EQ(lost, 1);
    Bytes q = rtp(2, 1, 33, sevenPackets(s, 1));
    r.onRtpPacket(q.data(), 0, int(q.size()));
    CHECK_EQ(restored, 1); // FR-045
    CHECK(!r.isLost());
}

TEST(rtp_udpLoopbackReceives) {
    RtpReceiver r(1, m11::Clock::system(), m11::Diag::none(), 3'000);
    m11::UdpRtpSource udp(0, r, m11::Diag::none());
    CHECK_EQ(udp.port() % 2, 0); // paran port za RTP
    int out = ::socket(AF_INET, SOCK_DGRAM, 0);
    CHECK(out >= 0);
    sockaddr_in to{};
    to.sin_family = AF_INET;
    to.sin_port = htons(uint16_t(udp.port()));
    to.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    SynthTs s;
    for (int i = 0; i < 20; i++) {
        Bytes p = rtp(i, 9, 33, sevenPackets(s, i));
        ::sendto(out, p.data(), p.size(), 0, reinterpret_cast<sockaddr *>(&to), sizeof to);
    }
    ::close(out);
    for (int i = 0; i < 40 && r.stats().rtpPackets < 20; i++) std::this_thread::sleep_for(std::chrono::milliseconds(25));
    CHECK_EQ(r.stats().rtpPackets, int64_t(20));
    udp.close(); // nit prijema se zaustavlja i čeka (NFR-N04)
}
