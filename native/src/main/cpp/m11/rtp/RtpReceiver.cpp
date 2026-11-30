#include "RtpReceiver.h"

#include "m11/ts/TsPacket.h"

#include <algorithm>

namespace m11 {

namespace {
constexpr const char *kTag = "RTP";
}

std::string RtpStats::toString() const {
    return "RTP " + std::to_string(rtpPackets) + " (izgubljeno " + std::to_string(lostPackets) + ", kasno/dupl. "
            + std::to_string(duplicateOrLate) + ", neispravno " + std::to_string(malformed) + "), TS "
            + std::to_string(tsPackets) + ", " + std::to_string(bitrateBps / 1000) + " kb/s"
            + (receiving ? "" : ", NEMA PRIJEMA");
}

RtpReceiver::RtpReceiver(int64_t routeId, const Clock &clock, Diag &diag, int64_t lossTimeoutMs)
        : routeId_(routeId), clock_(clock), diag_(diag), lossTimeoutMs_(lossTimeoutMs),
          lastPacketMs_(clock.monotonicMs()), rateWindowStartMs_(clock.monotonicMs()) {}

void RtpReceiver::addSink(TsSink *sink) {
    std::lock_guard<std::mutex> g(mutex_);
    sinks_.push_back(sink);
}

bool RtpReceiver::hasSink(TsSink *sink) const {
    std::lock_guard<std::mutex> g(mutex_);
    return std::find(sinks_.begin(), sinks_.end(), sink) != sinks_.end();
}

void RtpReceiver::removeSink(TsSink *sink) {
    std::lock_guard<std::mutex> g(mutex_);
    sinks_.erase(std::remove(sinks_.begin(), sinks_.end(), sink), sinks_.end());
}

void RtpReceiver::setListener(LostListener onLost, RestoredListener onRestored) {
    std::lock_guard<std::mutex> g(mutex_);
    onLost_ = std::move(onLost);
    onRestored_ = std::move(onRestored);
}

void RtpReceiver::start() {
    lastPacketMs_ = clock_.monotonicMs();
    started_ = true;
}

void RtpReceiver::stop() { started_ = false; }

void RtpReceiver::onRtpPacket(const uint8_t *b, int off, int len) {
    if (len < 12 || ((b[off] >> 6) & 0x3) != 2) {
        malformed_++;
        return;
    }
    bool padding = (b[off] & 0x20) != 0;
    bool extension = (b[off] & 0x10) != 0;
    int csrc = b[off] & 0x0F;
    int pt = b[off + 1] & 0x7F;
    int seq = (b[off + 2] << 8) | b[off + 3];
    int64_t pktSsrc = (int64_t(b[off + 8]) << 24) | (b[off + 9] << 16) | (b[off + 10] << 8) | b[off + 11];
    int header = 12 + 4 * csrc;
    if (extension) {
        if (len < header + 4) {
            malformed_++;
            return;
        }
        header += 4 + 4 * ((b[off + header + 2] << 8) | b[off + header + 3]);
    }
    int payloadLen = len - header;
    if (padding && payloadLen > 0) payloadLen -= b[off + len - 1];
    if (pt != 33 || payloadLen < ts::kPacketSize) {
        malformed_++;
        return;
    }
    if (pktSsrc != ssrc_) { // novi izvor (npr. nova RTSP sesija): redosled kreće iznova
        ssrc_ = pktSsrc;
        expectedSeq_ = -1;
    }
    if (expectedSeq_ >= 0) {
        int diff = (seq - expectedSeq_) & 0xFFFF;
        if (diff >= 0x8000) { // stariji od očekivanog: duplikat ili zakasneli paket
            duplicateOrLate_++;
            return;
        }
        if (diff > 0) {
            lostPackets_ += diff;
            diag_.w(kTag, "ruta " + std::to_string(routeId_) + ": izgubljeno " + std::to_string(diff) + " RTP paketa (seq "
                    + std::to_string(expectedSeq_) + "→" + std::to_string(seq) + ")");
        }
    }
    expectedSeq_ = (seq + 1) & 0xFFFF;
    int64_t now = clock_.monotonicMs();
    lastPacketMs_ = now;
    rtpPackets_++;
    int whole = (payloadLen / ts::kPacketSize) * ts::kPacketSize;
    if (whole != payloadLen) malformed_++;
    int p = off + header;
    if (!ts::sync(b, p)) { // RFC 2250: payload počinje celim TS paketom
        malformed_++;
        return;
    }
    tsPackets_ += whole / ts::kPacketSize;
    bytes_ += whole;
    rateWindowBytes_ += whole;
    if (now - rateWindowStartMs_ >= 1000) {
        bitrateBps_ = rateWindowBytes_ * 8'000 / (now - rateWindowStartMs_);
        rateWindowStartMs_ = now;
        rateWindowBytes_ = 0;
    }
    std::vector<TsSink *> sinks;
    RestoredListener restored;
    {
        std::lock_guard<std::mutex> g(mutex_);
        sinks = sinks_;
        restored = onRestored_;
    }
    for (TsSink *s : sinks) s->onTs(routeId_, b, p, whole);
    if (lost_) {
        lost_ = false;
        diag_.i(kTag, "ruta " + std::to_string(routeId_) + ": prijem obnovljen");
        if (restored) restored(routeId_);
    }
}

void RtpReceiver::checkTimeout() {
    if (!started_ || lost_) return;
    int64_t silent = clock_.monotonicMs() - lastPacketMs_;
    if (silent >= lossTimeoutMs_) {
        lost_ = true;
        bitrateBps_ = 0;
        diag_.w(kTag, "ruta " + std::to_string(routeId_) + ": nema RTP paketa " + std::to_string(silent)
                + " ms – prekid prijema");
        LostListener l;
        {
            std::lock_guard<std::mutex> g(mutex_);
            l = onLost_;
        }
        if (l) l(routeId_);
    }
}

RtpStats RtpReceiver::stats() const {
    RtpStats s;
    s.rtpPackets = rtpPackets_;
    s.tsPackets = tsPackets_;
    s.bytes = bytes_;
    s.lostPackets = lostPackets_;
    s.duplicateOrLate = duplicateOrLate_;
    s.malformed = malformed_;
    s.receiving = !lost_;
    s.bitrateBps = bitrateBps_;
    return s;
}

} // namespace m11
