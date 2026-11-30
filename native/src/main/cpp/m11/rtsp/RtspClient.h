// MW-06 RTSP Client (RFC 2326): kontrola jedne medijske sesije – DESCRIBE / SETUP / PLAY / TEARDOWN
// (FR-007.02, FR-031.03). Jedna nit čita sa TCP veze: RTSP odgovore prosleđuje pozivaocu, a interleaved RTP
// okvire ('$') direktno RTP prijemniku. Lokalni Pause/Resume ne koristi RTSP PAUSE (D10).
// C++ port m11.core.rtsp.RtspClient; za razliku od Jave, nit čitanja se pri zatvaranju zaustavlja i čeka (NFR-N04).
#pragma once

#include "m11/platform/Diag.h"

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <map>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>

namespace m11 {

/** Greška RTSP sesije: mreža, istek roka ili neuspešan status odgovora (status -1 = nema statusa). */
class RtspException : public std::runtime_error {
public:
    RtspException(const std::string &message, int status) : std::runtime_error(message), status(status) {}
    const int status;
};

/** RTSP odgovor: status, zaglavlja (nazivi u malim slovima) i telo (npr. SDP). */
struct RtspResponse {
    int status = 0;
    std::string reason;
    std::map<std::string, std::string> headers;
    std::string body;

    /** Vrednost zaglavlja (naziv bez obzira na velika i mala slova), ili prazan string. */
    std::string header(const std::string &name) const;
    bool hasHeader(const std::string &name) const;
    int cseq() const;
};

class RtspClient {
public:
    using InterleavedListener = std::function<void(int channel, const uint8_t *data, int len)>;
    /** Veza je zatvorena ili prekinuta (sistemski događaj); ne poziva se posle close(). */
    using ConnectionListener = std::function<void(const std::string &reason)>;

    enum class Transport { TcpInterleaved, Udp };

    RtspClient(std::string url, Diag &diag, int timeoutMs);
    ~RtspClient();
    RtspClient(const RtspClient &) = delete;
    RtspClient &operator=(const RtspClient &) = delete;

    void setInterleavedListener(InterleavedListener l);
    void setConnectionListener(ConnectionListener l);
    const std::string &url() const { return url_; }
    std::string session() const;
    int sessionTimeoutSec() const { return sessionTimeoutSec_; }

    /** TCP veza ka serveru i početak niti čitanja. @throws RtspException */
    void connect();
    /** DESCRIBE: SDP mora opisivati MPEG-TS preko RTP-a (PT 33); određuje kontrolni URL toka. */
    std::string describe();
    /** SETUP preko TCP interleaved (kanali 0-1). */
    void setupInterleaved();
    /** SETUP preko UDP-a: server šalje RTP na clientRtpPort. */
    void setupUdp(int clientRtpPort);
    void play();
    /** Održavanje sesije (keep-alive), naročito za UDP transport. */
    void keepAlive();
    /** TEARDOWN + zatvaranje veze i zaustavljanje niti čitanja (FR-007.08). Greške se samo beleže. */
    void close();

    RtspResponse request(const std::string &method, const std::string &url,
                         const std::initializer_list<std::string> &headers = {});

private:
    struct Item {
        bool error;
        std::string message;
        RtspResponse response;
    };

    void setup(const std::string &transport);
    void readLoop();
    void push(Item item);

    const std::string url_;
    std::string host_;
    int port_ = 554;
    Diag &diag_;
    const int timeoutMs_;

    int fd_ = -1;
    std::thread reader_;
    std::mutex writeMutex_;
    std::mutex requestMutex_;
    mutable std::mutex stateMutex_;
    std::condition_variable responsesCv_;
    std::deque<Item> responses_;
    InterleavedListener interleaved_;
    ConnectionListener connectionListener_;
    std::atomic<bool> closed_{false};
    int cseq_ = 1;
    std::string session_;
    int sessionTimeoutSec_ = 60;
    std::string controlUrl_;
};

} // namespace m11
