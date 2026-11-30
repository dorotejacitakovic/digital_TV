// C++ port TimeshiftBufferTest: MW-08 (HLR-023, HLR-026, HLR-030, HLR-032; TR-010, TR-011; NFR-005).
#include "SynthTs.h"
#include "test.h"

#include "m11/buffer/TimeshiftBuffer.h"
#include "m11/ts/TsPacket.h"

#include <algorithm>
#include <cstdlib>
#include <thread>

using namespace m11test;
using m11::Diag;
using m11::Quality;
using m11::TimeshiftBuffer;
using m11::ts::kPacketSize;

namespace {

std::unique_ptr<TimeshiftBuffer> buffer(int64_t capacityMs) {
    return std::make_unique<TimeshiftBuffer>(capacityMs, int64_t(512) << 20, Diag::none());
}

/** U delovima kao RTP (7 TS paketa). */
void write(TimeshiftBuffer &b, int64_t route, const Bytes &ts) {
    for (size_t o = 0; o < ts.size(); o += 7 * kPacketSize) {
        b.onTs(route, ts.data(), int(o), int(std::min<size_t>(7 * kPacketSize, ts.size() - o)));
    }
}

Bytes readAll(TimeshiftBuffer &b, TimeshiftBuffer::Reader &r) {
    Bytes out;
    uint8_t buf[10'000];
    int n;
    while ((n = b.read(r, buf, 0, int(sizeof buf), 0)) > 0) out.insert(out.end(), buf, buf + n);
    return out;
}

std::vector<int64_t> videoPts(const Bytes &ts) {
    std::vector<int64_t> l;
    for (size_t o = 0; o + kPacketSize <= ts.size(); o += kPacketSize) {
        int64_t p = m11::ts::videoPesPts(ts.data(), int(o));
        if (p >= 0) l.push_back(p);
    }
    return l;
}

} // namespace

TEST(buf_capacityIsMediaTimeIndependentOfBitrate) {
    for (int packetsPerFrame : {3, 30}) { // ~0,7 Mb/s i ~7 Mb/s
        auto b = buffer(3'000);
        b->reset(1, 1, Quality::Low);
        SynthTs s;
        write(*b, 1, s.stream(0, 250, packetsPerFrame)); // 10 s
        m11::BufferWindow w = b->window();
        CHECK_MSG(std::llabs(w.liveTimeMs - 10'000) <= 100, "vremenska osa iz PCR-a: " << w.liveTimeMs);
        CHECK_MSG(w.availableMs() >= 1'900 && w.availableMs() <= 3'100,
                  "TR-011: raspoloživo ~3 s nezavisno od bitrate-a, dobijeno " << w.availableMs() << " ms");
        CHECK(w.oldestPlayable >= w.oldestOffset);  // FR-023.08
        CHECK(w.newestPlayable > w.oldestPlayable); // FR-023.09
    }
}

TEST(buf_readerWaitsForNewDataAndExpiresWhenOverwritten) {
    auto b = buffer(2'000);
    b->reset(1, 1, Quality::Low);
    SynthTs s;
    write(*b, 1, s.stream(0, 25, 5));
    auto r = b->openReader(b->oldestPlayable());
    CHECK(r != nullptr);
    readAll(*b, *r);
    uint8_t one[188];
    CHECK_EQ(b->read(*r, one, 0, 188, 50), TimeshiftBuffer::kReadWait); // WAIT nije kraj toka
    write(*b, 1, s.stream(25, 10, 5));
    CHECK_MSG(b->read(*r, one, 0, 188, 0) > 0, "FR-023.06: čitanje dok traje upis");
    // pauza: čitač stoji, upis se nastavlja dok pozicija ne bude prepisana (FR-023.02, FR-026.01)
    write(*b, 1, s.stream(35, 150, 5));
    CHECK_EQ(b->read(*r, one, 0, 188, 0), TimeshiftBuffer::kReadExpired);
    CHECK(!b->isAvailable(b->readerPosition(*r)));
    CHECK_MSG(b->openReader(b->oldestPlayable()) != nullptr, "FR-026.02: nastavak od najstarije pozicije");
}

TEST(buf_readerPrefixStartsWithPatPmtThenKeyframe) {
    auto b = buffer(60'000);
    b->reset(1, 1, Quality::Medium);
    SynthTs s;
    write(*b, 1, s.stream(0, 60, 4));
    int64_t pos = b->playableAtOrBefore(b->window().writeOffset);
    auto r = b->openReader(pos);
    Bytes data = readAll(*b, *r);
    CHECK_EQ(m11::ts::pid(data.data(), 0), 0);                     // prvi je PAT
    CHECK_EQ(m11::ts::pid(data.data(), 188), SynthTs::kPmtPid);    // drugi je PMT
    CHECK(m11::ts::randomAccessIndicator(data.data(), 376));       // zatim ključni kadar
}

TEST(buf_concurrentWriteAndReadPreserveIntegrity) {
    auto b = buffer(600'000);
    b->reset(1, 1, Quality::High);
    SynthTs s;
    Bytes first = s.stream(0, 1, 3);
    write(*b, 1, first);
    auto r = b->openReader(b->window().oldestOffset);
    Bytes all = s.stream(1, 2'000, 6);
    std::thread writer([&] { write(*b, 1, all); });
    Bytes got;
    uint8_t buf[3'000];
    size_t expected = 2 * kPacketSize + first.size() + all.size(); // + PAT/PMT prefiks
    bool stalled = false;
    while (got.size() < expected) {
        int n = b->read(*r, buf, 0, int(sizeof buf), 2'000);
        if (n <= 0) {
            stalled = true;
            break;
        }
        got.insert(got.end(), buf, buf + n);
    }
    writer.join();
    CHECK_MSG(!stalled, "čitanje ne sme da stane dok producent piše");
    CHECK_EQ(m11::ts::pid(got.data(), 0), 0); // čitač prvo vraća PAT/PMT segmenta
    Bytes g(got.begin() + 2 * kPacketSize, got.end());
    Bytes e = first;
    append(e, all);
    CHECK_MSG(g == e, "NFR-005: pročitano = primljeno, isti redosled (FR-023.05)");
}

TEST(buf_resetDropsPreviousServiceAndStaleRoute) {
    auto b = buffer(60'000);
    b->reset(1, 1, Quality::Low);
    SynthTs s1;
    write(*b, 1, s1.stream(0, 50, 4));
    auto old = b->openReader(b->oldestPlayable());
    b->reset(2, 2, Quality::Low);
    uint8_t one[188];
    CHECK_EQ(b->read(*old, one, 0, 188, 0), TimeshiftBuffer::kReadClosed);
    CHECK_EQ(b->window().bytes, int64_t(0)); // FR-030.01: sadržaj prethodnog servisa obrisan
    SynthTs s2;
    write(*b, 1, s2.stream(50, 10, 4)); // zakasneli paketi stare rute
    CHECK_EQ(b->window().bytes, int64_t(0)); // FR-030.04: zakasneli podaci se odbacuju
    CHECK(b->staleBytesDropped() > 0);
}

TEST(buf_qualitySpliceHasNoGapOrRepeatAndKeepsOldContent) {
    auto b = buffer(60'000);
    int64_t boundary = -1;
    b->setListener([&](int64_t, Quality, int64_t off) { boundary = off; });
    b->reset(1, 1, Quality::Low);
    SynthTs low, high;
    write(*b, 1, low.stream(0, 60, 3));  // LOW kadrovi 0–59
    b->beginCandidate(2, Quality::High);
    write(*b, 2, high.stream(55, 30, 12)); // HIGH stiže od kadra 55 (ključni na 75)
    CHECK_MSG(b->candidateReady(), "FR-031.04: kandidat ima ključni kadar posle poslednjeg upisanog");
    CHECK(b->requestCommit());
    write(*b, 1, low.stream(60, 30, 3)); // stara ruta nastavlja do kadra K=75
    write(*b, 2, high.stream(85, 20, 12));
    CHECK_MSG(boundary >= 0, "granica G upisana");
    auto segs = b->segments();
    CHECK_EQ(segs.size(), size_t(2));
    CHECK(segs[0]->quality == Quality::Low); // FR-032.03: stari sadržaj ostaje LOW
    CHECK(segs[1]->quality == Quality::High);
    CHECK(b->segmentAt(b->window().writeOffset - 188)->quality == Quality::High); // FR-034.01
    auto r = b->openReader(b->window().oldestOffset);
    std::vector<int64_t> pts = videoPts(readAll(*b, *r));
    CHECK_EQ(pts.size(), size_t(105)); // kadrovi 0–104 tačno jednom
    for (size_t i = 1; i < pts.size(); i++) {
        CHECK_MSG(pts[i] - pts[i - 1] == 3600, "FR-032.05: bez preskoka i ponavljanja na granici (kadar " << i << ")");
    }
}

TEST(buf_abortedCandidateLeavesBufferUntouched) {
    auto b = buffer(60'000);
    b->reset(1, 1, Quality::Medium);
    SynthTs s;
    write(*b, 1, s.stream(0, 40, 3));
    int64_t before = b->window().writeOffset;
    b->beginCandidate(2, Quality::High);
    SynthTs c1, c2;
    write(*b, 2, c1.stream(30, 30, 12));
    b->abortCandidate();
    write(*b, 2, c2.stream(60, 5, 12)); // kasni paketi odbačenog kandidata
    CHECK_EQ(b->window().writeOffset, before); // FR-037.03: bafer nepromenjen
    CHECK_EQ(b->segments().size(), size_t(1));
    write(*b, 1, s.stream(40, 5, 3));
    CHECK(b->window().writeOffset > before); // FR-037.02: prethodna isporuka se nastavlja
}

TEST(buf_lagIsMeasuredInMediaTime) {
    auto b = buffer(60'000);
    b->reset(1, 1, Quality::Low);
    SynthTs s;
    write(*b, 1, s.stream(0, 250, 3)); // 10 s
    int64_t pos = b->playableAtOrBefore(b->window().writeOffset);
    CHECK_MSG(b->lagMs(pos) <= 1'000, "najnovija reproduktivna pozicija je blizu LIVE");
    int64_t old = b->oldestPlayable();
    CHECK_MSG(std::llabs(b->lagMs(old) - 10'000) <= 100, "FR-029.01: zaostatak = LIVE − pozicija, " << b->lagMs(old));
}

TEST(buf_releaseClosesReaders) {
    auto b = buffer(60'000);
    b->reset(1, 1, Quality::Low);
    SynthTs s;
    write(*b, 1, s.stream(0, 30, 3));
    auto r = b->openReader(b->oldestPlayable());
    b->release();
    uint8_t one[188];
    CHECK_EQ(b->read(*r, one, 0, 188, 0), TimeshiftBuffer::kReadClosed);
    CHECK(b->openReader(0) == nullptr);
    CHECK_EQ(b->window().bytes, int64_t(0));
}
