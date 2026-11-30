// UDP transport za RTP (alternativa interleaved TCP-u). Vezuje se na paran port (RTP); sledeći neparan je
// predviđen za RTCP (ne koristi se). U emulatoru zahteva preusmeravanje porta (adb emu redir).
// C++ port m11.core.rtp.UdpRtpSource; nit prijema se pri zatvaranju zaustavlja i čeka (NFR-N04).
#pragma once

#include "RtpReceiver.h"

#include <atomic>
#include <thread>

namespace m11 {

class UdpRtpSource {
public:
    /** @param port 0 = prvi slobodan paran port. @throws std::runtime_error */
    UdpRtpSource(int port, RtpReceiver &receiver, Diag &diag);
    ~UdpRtpSource();
    UdpRtpSource(const UdpRtpSource &) = delete;
    UdpRtpSource &operator=(const UdpRtpSource &) = delete;

    int port() const { return port_; }
    void close();

private:
    void loop();

    RtpReceiver &receiver_;
    Diag &diag_;
    int fd_ = -1;
    int port_ = 0;
    std::atomic<bool> running_{true};
    std::thread thread_;
};

} // namespace m11
