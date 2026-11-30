#include "PsiParser.h"

#include "Crc32Mpeg.h"
#include "TsPacket.h"

namespace m11::ts {

PsiParser::PsiParser(Listener &listener)
        : listener_(listener), patAssembler_([this](const uint8_t *s, int len) { onPatSection(s, len); }) {}

void PsiParser::reset() {
    patAssembler_.reset();
    pmtAssembler_.reset();
    pmtPid_ = -1;
    pat_.reset();
    pmt_.reset();
}

int PsiParser::ccErrors() const {
    return patAssembler_.ccErrors() + (pmtAssembler_ ? pmtAssembler_->ccErrors() : 0);
}

void PsiParser::feed(const uint8_t *b, int off, int len) {
    for (int o = off; o + kPacketSize <= off + len; o += kPacketSize) {
        if (!sync(b, o)) continue;
        packets_++;
        int p = pid(b, o);
        if (p == kPidPat) {
            patAssembler_.push(b, o); // FR-038.01
        } else if (p == pmtPid_ && pmtAssembler_) {
            pmtAssembler_->push(b, o); // FR-039.01
        }
    }
}

bool PsiParser::checkSection(const uint8_t *s, int len, int tableId, const char *name) {
    if (s[0] != tableId) return false; // druga tabela na istom PID-u
    if ((s[1] & 0x80) == 0 || len < 12) {
        syntaxErrors_++;
        listener_.onSectionError(std::string(name) + ": neispravna sintaksa sekcije");
        return false;
    }
    if (!crc32MpegValid(s, len)) {
        crcErrors_++;
        listener_.onSectionError(std::string(name) + ": pogrešan CRC_32, sekcija odbačena");
        return false;
    }
    return (s[5] & 0x01) != 0; // current_next_indicator
}

void PsiParser::onPatSection(const uint8_t *s, int len) {
    if (!checkSection(s, len, 0x00, "PAT")) return;
    int tsid = (s[3] << 8) | s[4];
    int version = (s[5] >> 1) & 0x1F;
    if (pat_ && pat_->version == version && pat_->transportStreamId == tsid) return; // ponovljena tabela
    auto pat = std::make_shared<PatTable>();
    pat->transportStreamId = tsid;
    pat->version = version;
    for (int q = 8; q + 4 <= len - 4; q += 4) {
        int pn = (s[q] << 8) | s[q + 1];               // FR-038.03
        int pmtPid = ((s[q + 2] & 0x1F) << 8) | s[q + 3]; // FR-038.04
        if (pn == 0) pat->networkPid = pmtPid; else pat->programs.push_back({pn, pmtPid});
    }
    pat_ = pat;
    int target = expectedProgram_ > 0 ? pat->pmtPidOf(expectedProgram_) : -1;
    if (target < 0 && !pat->programs.empty()) target = pat->programs.front().pmtPid;
    if (target >= 0 && target != pmtPid_) {
        pmtPid_ = target;
        pmt_.reset();
        pmtAssembler_ = std::make_unique<SectionAssembler>(
                [this](const uint8_t *sec, int n) { onPmtSection(sec, n); });
    }
    listener_.onPat(pat_);
}

void PsiParser::onPmtSection(const uint8_t *s, int len) {
    if (!checkSection(s, len, 0x02, "PMT")) return;
    int program = (s[3] << 8) | s[4];                  // FR-039.03
    int version = (s[5] >> 1) & 0x1F;
    if (pmt_ && pmt_->version == version && pmt_->programNumber == program) return;
    auto pmt = std::make_shared<PmtTable>();
    pmt->programNumber = program;
    pmt->pmtPid = pmtPid_;
    pmt->version = version;
    pmt->pcrPid = ((s[8] & 0x1F) << 8) | s[9];         // FR-039.04
    int infoLen = ((s[10] & 0x0F) << 8) | s[11];
    int q = 12 + infoLen;
    int end = len - 4;
    while (q + 5 <= end) {
        int type = s[q];                                // FR-039.06
        int esPid = ((s[q + 1] & 0x1F) << 8) | s[q + 2]; // FR-039.05
        int esInfo = ((s[q + 3] & 0x0F) << 8) | s[q + 4];
        pmt->streams.push_back({type, esPid});
        q += 5 + esInfo;
    }
    if (q != end) {
        syntaxErrors_++;
        listener_.onSectionError("PMT: dužine elementarnih tokova ne odgovaraju dužini sekcije");
        return;
    }
    pmt_ = pmt;
    listener_.onPmt(pmt_);
}

} // namespace m11::ts
