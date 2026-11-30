// C++ port PsiParserTest: MW-11 (HLR-038, HLR-039, FR-038.01–039.06) nad sintetičkim sekcijama.
#include "SynthTs.h"
#include "test.h"

#include "m11/ts/PsiParser.h"
#include "m11/ts/TsPacket.h"

#include <cstring>

using namespace m11test;
using m11::ts::PatTable;
using m11::ts::PmtTable;
using m11::ts::PsiParser;
using m11::ts::StreamKind;

namespace {

struct Recorder : PsiParser::Listener {
    std::vector<std::shared_ptr<const PatTable>> pats;
    std::vector<std::shared_ptr<const PmtTable>> pmts;
    std::vector<std::string> errors;

    void onPat(const std::shared_ptr<const PatTable> &pat) override { pats.push_back(pat); }
    void onPmt(const std::shared_ptr<const PmtTable> &pmt) override { pmts.push_back(pmt); }
    void onSectionError(const std::string &reason) override { errors.push_back(reason); }
};

struct Fixture {
    Recorder rec;
    PsiParser parser{rec};
    SynthTs s;

    void feed(const Bytes &ts) { parser.feed(ts.data(), 0, int(ts.size())); }
};

} // namespace

TEST(psi_parsesPatAndPmt) {
    Fixture f;
    f.feed(f.s.packetizeSection(0, SynthTs::patSection(0)));
    f.feed(f.s.packetizeSection(SynthTs::kPmtPid, SynthTs::pmtSection(0, 0)));
    CHECK_EQ(f.rec.pats.size(), size_t(1));
    CHECK_EQ(f.rec.pats[0]->pmtPidOf(101), SynthTs::kPmtPid); // FR-038.03/04
    CHECK_EQ(f.rec.pmts.size(), size_t(1));
    const PmtTable &p = *f.rec.pmts[0];
    CHECK_EQ(p.programNumber, 101);                 // FR-039.03
    CHECK_EQ(p.pcrPid, SynthTs::kVideoPid);         // FR-039.04
    CHECK_EQ(p.streams.size(), size_t(2));
    CHECK_EQ(p.streams[0].pid, SynthTs::kVideoPid); // FR-039.05
    CHECK_EQ(p.streams[0].streamType, 0x1B);        // FR-039.06
    CHECK(p.streams[0].kind() == StreamKind::Video); // FR-041.08
    CHECK(p.streams[1].kind() == StreamKind::Audio);
    CHECK_EQ(p.streams[1].typeName(), std::string("AAC (ADTS)"));
}

TEST(psi_assemblesPmtSpanningSeveralPackets) {
    Fixture f;
    Bytes ts = f.s.packetizeSection(SynthTs::kPmtPid, SynthTs::pmtSection(0, 400));
    CHECK_MSG(ts.size() >= size_t(3 * m11::ts::kPacketSize), "sekcija mora zauzeti više paketa");
    f.feed(f.s.packetizeSection(0, SynthTs::patSection(0)));
    f.feed(ts);
    CHECK_EQ(f.rec.pmts.size(), size_t(1)); // FR-039.02
    CHECK_EQ(f.rec.pmts[0]->streams.size(), size_t(2));
}

TEST(psi_rejectsSectionWithBadCrc) {
    Fixture f;
    Bytes pat = SynthTs::patSection(0);
    pat[10] ^= 0x01; // promena PMT PID-a bez ispravke CRC-a
    f.feed(f.s.packetizeSection(0, pat));
    CHECK(f.rec.pats.empty());
    CHECK_EQ(f.parser.crcErrors(), 1);
    CHECK(!f.rec.errors.empty());
}

TEST(psi_repeatedTablesReportedOnceAndVersionChangeReportedAgain) {
    Fixture f;
    for (int i = 0; i < 5; i++) {
        f.feed(f.s.packetizeSection(0, SynthTs::patSection(0)));
        f.feed(f.s.packetizeSection(SynthTs::kPmtPid, SynthTs::pmtSection(0, 0)));
    }
    CHECK_EQ(f.rec.pats.size(), size_t(1));
    CHECK_EQ(f.rec.pmts.size(), size_t(1));
    f.feed(f.s.packetizeSection(SynthTs::kPmtPid, SynthTs::pmtSection(1, 0)));
    CHECK_EQ(f.rec.pmts.size(), size_t(2));
    CHECK_EQ(f.rec.pmts[1]->version, 1);
}

TEST(psi_handlesPointerFieldWithTailOfPreviousSection) {
    // PMT v0 se prostire kroz dva paketa; u drugom paketu pointer_field preskače njen kraj,
    // a odmah iza počinje PMT v1 (FR-039.02, ISO/IEC 13818-1 §2.4.4.2).
    Fixture f;
    f.feed(f.s.packetizeSection(0, SynthTs::patSection(0)));
    Bytes a = SynthTs::pmtSection(0, 300);
    Bytes b = SynthTs::pmtSection(1, 0);
    Bytes p1(188, 0);
    p1[0] = 0x47; p1[1] = 0x50; p1[2] = 0x00; p1[3] = 0x10; // PID 0x1000, PUSI
    p1[4] = 0;
    std::memcpy(p1.data() + 5, a.data(), 183);
    Bytes p2(188, 0xFF);
    p2[0] = 0x47; p2[1] = 0x50; p2[2] = 0x00; p2[3] = 0x11;
    int rest = int(a.size()) - 183;
    p2[4] = uint8_t(rest);
    std::memcpy(p2.data() + 5, a.data() + 183, size_t(rest));
    std::memcpy(p2.data() + 5 + rest, b.data(), b.size());
    Bytes ts = p1;
    append(ts, p2);
    f.feed(ts);
    CHECK_EQ(f.rec.pmts.size(), size_t(2));
    CHECK_EQ(f.rec.pmts[0]->version, 0);
    CHECK_EQ(f.rec.pmts[1]->version, 1);
    CHECK_EQ(f.parser.crcErrors(), 0);
}

TEST(psi_ccDiscontinuityDropsPartialSection) {
    Fixture f;
    f.feed(f.s.packetizeSection(0, SynthTs::patSection(0)));
    Bytes pmt = f.s.packetizeSection(SynthTs::kPmtPid, SynthTs::pmtSection(0, 400));
    // izostavi srednji paket → nedovršena sekcija se ne sme proglasiti ispravnom
    Bytes broken(pmt.begin(), pmt.begin() + 188);
    broken.insert(broken.end(), pmt.begin() + 376, pmt.end());
    f.feed(broken);
    CHECK(f.rec.pmts.empty());
    CHECK(f.parser.ccErrors() > 0);
}

TEST(psi_resetForgetsPreviousStream) {
    Fixture f;
    f.feed(f.s.packetizeSection(0, SynthTs::patSection(0)));
    f.feed(f.s.packetizeSection(SynthTs::kPmtPid, SynthTs::pmtSection(0, 0)));
    f.parser.reset();
    CHECK(f.parser.pat() == nullptr); // FR-040.05
    CHECK(f.parser.pmt() == nullptr);
}

TEST(psi_tablesToString) {
    Fixture f;
    f.feed(f.s.packetizeSection(0, SynthTs::patSection(0)));
    f.feed(f.s.packetizeSection(SynthTs::kPmtPid, SynthTs::pmtSection(0, 0)));
    CHECK_EQ(f.rec.pats[0]->toString(), std::string("PAT v0 tsid=1 [program 101 → PMT PID 0x1000]"));
    CHECK_MSG(f.rec.pmts[0]->toString().find("PID 0x0100 VIDEO (stream_type 0x1B, H.264/AVC)") != std::string::npos,
              f.rec.pmts[0]->toString());
}
