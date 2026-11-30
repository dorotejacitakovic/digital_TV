// MW-07 RTP Receiver: prima RTP pakete jedne rute, proverava zaglavlje (RFC 3550) i payload type 33 (MP2T,
// RFC 2250), prati redosled po sequence broju, izdvaja MPEG-TS (FR-007.03/04) i grana ga ka baferu i PSI parseru.
// Prekid prijema (nema paketa duže od roka) prijavljuje kao receiveLost, a ponovni dolazak kao receiveRestored
// (FR-044, rok 3 s). onRtpPacket se poziva iz jedne niti transporta. C++ port m11.core.rtp.RtpReceiver.
#pragma once

#include "TsSink.h"
#include "m11/platform/Clock.h"
#include "m11/platform/Diag.h"

#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

namespace m11 {

/** Snimak statistike prijema za tehnički panel i dijagnostiku. */
struct RtpStats {
    int64_t rtpPackets = 0;
    int64_t tsPackets = 0;
    int64_t bytes = 0;
    int64_t lostPackets = 0;
    int64_t duplicateOrLate = 0;
    int64_t malformed = 0;
    bool receiving = true;
    int64_t bitrateBps = 0;

    std::string toString() const;
};

class RtpReceiver {
public:
    static constexpr int64_t kDefaultLossTimeoutMs = 3'000;

    using LostListener = std::function<void(int64_t routeId)>;
    using RestoredListener = std::function<void(int64_t routeId)>;

    RtpReceiver(int64_t routeId, const Clock &clock, Diag &diag, int64_t lossTimeoutMs);

    int64_t routeId() const { return routeId_; }

    /** Potrošač mora živeti dok je povezan (vlasnik ga uklanja pre uništenja). */
    void addSink(TsSink *sink);
    bool hasSink(TsSink *sink) const;
    void removeSink(TsSink *sink);
    void setListener(LostListener onLost, RestoredListener onRestored);

    /** Početak nadzora (posle PLAY); rok za prvi paket teče od ovog trenutka. */
    void start();
    void stop();
    bool isLost() const { return lost_; }

    void onRtpPacket(const uint8_t *b, int off, int len);
    /** Vremenski događaj: poziva se periodično (npr. svakih 250 ms). */
    void checkTimeout();
    RtpStats stats() const;

private:
    const int64_t routeId_;
    const Clock &clock_;
    Diag &diag_;
    const int64_t lossTimeoutMs_;
    mutable std::mutex mutex_; // potrošači i slušaoci
    std::vector<TsSink *> sinks_;
    LostListener onLost_;
    RestoredListener onRestored_;

    int expectedSeq_ = -1;
    int64_t ssrc_ = -1;
    std::atomic<int64_t> lastPacketMs_;
    std::atomic<bool> lost_{false};
    std::atomic<bool> started_{false};
    std::atomic<int64_t> rtpPackets_{0}, tsPackets_{0}, bytes_{0}, lostPackets_{0}, duplicateOrLate_{0}, malformed_{0};
    int64_t rateWindowStartMs_;
    int64_t rateWindowBytes_ = 0;
    std::atomic<int64_t> bitrateBps_{0};
};

/** TsSink nad funkcijom (npr. grana ka PSI parseru). */
class FunctionTsSink final : public TsSink {
public:
    explicit FunctionTsSink(std::function<void(int64_t, const uint8_t *, int, int)> fn) : fn_(std::move(fn)) {}
    void onTs(int64_t routeId, const uint8_t *ts, int off, int len) override { fn_(routeId, ts, off, len); }

private:
    std::function<void(int64_t, const uint8_t *, int, int)> fn_;
};

} // namespace m11
