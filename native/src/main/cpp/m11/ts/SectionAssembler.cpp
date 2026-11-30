#include "SectionAssembler.h"

#include "TsPacket.h"

#include <cstring>
#include <utility>

namespace m11::ts {

SectionAssembler::SectionAssembler(Sink sink) : sink_(std::move(sink)), buf_(kMaxSection + kPacketSize) {}

void SectionAssembler::reset() {
    fill_ = 0;
    collecting_ = false;
    lastCc_ = -1;
}

void SectionAssembler::push(const uint8_t *b, int o) {
    if (transportError(b, o)) {
        reset();
        return;
    }
    int po = payloadOffset(b, o);
    if (po < 0) return;
    int cc = continuityCounter(b, o);
    if (lastCc_ >= 0 && cc != ((lastCc_ + 1) & 0x0F)) {
        if (cc == lastCc_) return; // duplikat paketa
        ccErrors_++;
        fill_ = 0;
        collecting_ = false;
    }
    lastCc_ = cc;
    int p = o + po;
    int end = o + kPacketSize;
    if (payloadUnitStart(b, o)) {
        int pointer = b[p];
        p++;
        if (collecting_ && p + pointer <= end) {
            append(b, p, pointer); // kraj prethodne sekcije
            drain();
        }
        p += pointer;
        fill_ = 0;
        collecting_ = true;
    } else if (!collecting_) {
        return; // čeka se početak sekcije
    }
    if (p < end) append(b, p, end - p);
    drain();
}

void SectionAssembler::append(const uint8_t *b, int off, int len) {
    if (fill_ + len > int(buf_.size())) {
        fill_ = 0;
        collecting_ = false;
        return;
    }
    std::memcpy(buf_.data() + fill_, b + off, size_t(len));
    fill_ += len;
}

void SectionAssembler::drain() {
    int pos = 0;
    while (true) {
        if (fill_ - pos < 1) break;
        if (buf_[pos] == 0xFF) { // stuffing: ostatak paketa nije sekcija
            pos = fill_;
            collecting_ = false;
            break;
        }
        if (fill_ - pos < 3) break;
        int len = 3 + (((buf_[pos + 1] & 0x0F) << 8) | buf_[pos + 2]);
        if (len > kMaxSection) {
            pos = fill_;
            collecting_ = false;
            break;
        }
        if (fill_ - pos < len) break;
        std::vector<uint8_t> section(buf_.begin() + pos, buf_.begin() + pos + len);
        sink_(section.data(), len);
        pos += len;
    }
    if (pos > 0) {
        std::memmove(buf_.data(), buf_.data() + pos, size_t(fill_ - pos));
        fill_ -= pos;
    }
    // Sekcija se završila tačno na kraju podataka: nova može početi samo u paketu sa PUSI.
    if (fill_ == 0) collecting_ = false;
}

} // namespace m11::ts
