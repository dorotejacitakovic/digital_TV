#include "MediaRoute.h"

#include <utility>

namespace m11 {

MediaRoute::MediaRoute(int64_t id, std::string service, Quality q, std::string loc, const Clock &clock, Diag &diag,
                       int rtspTimeoutMs, int64_t lossTimeoutMs)
        : routeId(id), serviceId(std::move(service)), quality(q), locator(std::move(loc)),
          rtsp_(locator, diag, rtspTimeoutMs), receiver_(id, clock, diag, lossTimeoutMs) {}

MediaRoute::~MediaRoute() { close(); }

void MediaRoute::open(RtspClient::Transport transport) {
    prepare(transport);
    start();
}

void MediaRoute::prepare(RtspClient::Transport transport) {
    std::lock_guard<std::mutex> g(mutex_);
    if (closed_) throw RtspException("Ruta je zatvorena", -1);
    rtsp_.connect();
    rtsp_.describe();
    if (transport == RtspClient::Transport::Udp) {
        udp_ = std::make_unique<UdpRtpSource>(0, receiver_, Diag::none());
        rtsp_.setupUdp(udp_->port());
    } else {
        rtsp_.setInterleavedListener([this](int ch, const uint8_t *data, int len) {
            if (ch == 0) receiver_.onRtpPacket(data, 0, len); // kanal 1 bi bio RTCP
        });
        rtsp_.setupInterleaved();
    }
}

void MediaRoute::start() {
    std::lock_guard<std::mutex> g(mutex_);
    if (closed_) throw RtspException("Ruta je zatvorena", -1);
    receiver_.start();
    rtsp_.play();
}

bool MediaRoute::isClosed() const {
    std::lock_guard<std::mutex> g(mutex_);
    return closed_;
}

void MediaRoute::close() {
    std::lock_guard<std::mutex> g(mutex_);
    if (closed_) return;
    closed_ = true;
    receiver_.stop();
    rtsp_.close();
    if (udp_) udp_->close();
}

std::string MediaRoute::toString() const {
    return "Ruta " + std::to_string(routeId) + " " + serviceId + "/" + qualityName(quality);
}

} // namespace m11
