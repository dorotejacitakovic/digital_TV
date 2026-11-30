// Jedna medijska ruta (RouteId): RTSP sesija (MW-06) + RTP prijem (MW-07) za jedan lokator, tj. jedan servis u
// jednom kvalitetu. Session Manager pravi novu rutu pri promeni servisa ili kvaliteta i zatvara staru
// (FR-007.08). Otvaranje je blokirajuće i poziva se van UI niti. C++ port m11.core.session.MediaRoute.
#pragma once

#include "m11/model/Quality.h"
#include "m11/platform/Clock.h"
#include "m11/platform/Diag.h"
#include "m11/rtp/RtpReceiver.h"
#include "m11/rtp/UdpRtpSource.h"
#include "m11/rtsp/RtspClient.h"

#include <memory>
#include <mutex>
#include <string>

namespace m11 {

class MediaRoute {
public:
    MediaRoute(int64_t routeId, std::string serviceId, Quality quality, std::string locator, const Clock &clock,
               Diag &diag, int rtspTimeoutMs, int64_t lossTimeoutMs);
    ~MediaRoute();
    MediaRoute(const MediaRoute &) = delete;
    MediaRoute &operator=(const MediaRoute &) = delete;

    const int64_t routeId;
    const std::string serviceId;
    const Quality quality;
    const std::string locator;

    RtpReceiver &receiver() { return receiver_; }
    RtspClient &rtsp() { return rtsp_; }
    void addSink(TsSink *sink) { receiver_.addSink(sink); }
    /** Potrošač koji ruta poseduje (npr. PSI parser rute): živi koliko i ruta. */
    void addOwnedSink(std::shared_ptr<TsSink> sink) {
        receiver_.addSink(sink.get());
        std::lock_guard<std::mutex> g(mutex_);
        ownedSinks_.push_back(std::move(sink));
    }
    bool hasSink(TsSink *sink) const { return receiver_.hasSink(sink); }

    /** DESCRIBE → SETUP → PLAY (FR-007.02/03); posle povratka RTP paketi teku ka prijemniku. @throws */
    void open(RtspClient::Transport transport);
    /** DESCRIBE → SETUP: proverava lokator i uspostavlja transport, bez početka isporuke. @throws */
    void prepare(RtspClient::Transport transport);
    /** PLAY: početak isporuke; potrošači (bafer, parser) moraju biti povezani pre poziva. @throws */
    void start();
    bool isClosed() const;
    /** TEARDOWN, zatvaranje veze i zaustavljanje niti prijema. */
    void close();
    std::string toString() const;

private:
    RtspClient rtsp_;
    RtpReceiver receiver_;
    std::unique_ptr<UdpRtpSource> udp_;
    std::vector<std::shared_ptr<TsSink>> ownedSinks_;
    mutable std::mutex mutex_;
    bool closed_ = false;
};

} // namespace m11
