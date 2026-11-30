#include "RtspClient.h"

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstring>
#include <regex>
#include <vector>

#include <fcntl.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

namespace m11 {

namespace {
constexpr const char *kTag = "RTSP";

std::string lower(std::string s) {
    for (char &c : s) c = char((c >= 'A' && c <= 'Z') ? c + 32 : c);
    return s;
}

std::string trim(const std::string &s) {
    size_t a = s.find_first_not_of(" \t\r\n");
    if (a == std::string::npos) return "";
    size_t b = s.find_last_not_of(" \t\r\n");
    return s.substr(a, b - a + 1);
}

bool startsWith(const std::string &s, const std::string &p) { return s.compare(0, p.size(), p) == 0; }

/** Baferisano čitanje sa TCP soketa (nit čitanja); izuzetak pri kraju veze ili grešci. */
class SocketInput {
public:
    explicit SocketInput(int fd) : fd_(fd), buf_(1 << 16) {}

    uint8_t byte() {
        if (pos_ == end_) fill();
        return buf_[pos_++];
    }

    void fully(uint8_t *dst, size_t n) {
        while (n > 0) {
            if (pos_ == end_) fill();
            size_t k = std::min(n, end_ - pos_);
            std::memcpy(dst, buf_.data() + pos_, k);
            pos_ += k;
            dst += k;
            n -= k;
        }
    }

private:
    void fill() {
        ssize_t n;
        do {
            n = ::recv(fd_, buf_.data(), buf_.size(), 0);
        } while (n < 0 && errno == EINTR);
        if (n == 0) throw std::runtime_error("server je zatvorio vezu");
        if (n < 0) throw std::runtime_error(std::strerror(errno));
        pos_ = 0;
        end_ = size_t(n);
    }

    int fd_;
    std::vector<uint8_t> buf_;
    size_t pos_ = 0, end_ = 0;
};
} // namespace

// ------------------------------------------------------------------ RtspResponse

std::string RtspResponse::header(const std::string &name) const {
    auto it = headers.find(lower(name));
    return it != headers.end() ? it->second : std::string();
}

bool RtspResponse::hasHeader(const std::string &name) const { return headers.count(lower(name)) > 0; }

int RtspResponse::cseq() const {
    std::string c = header("CSeq");
    if (c.empty()) return -1;
    try {
        return std::stoi(trim(c));
    } catch (...) {
        return -1;
    }
}

// ------------------------------------------------------------------ RtspClient

RtspClient::RtspClient(std::string url, Diag &diag, int timeoutMs)
        : url_(std::move(url)), diag_(diag), timeoutMs_(timeoutMs) {
    // rtsp://host[:port]/putanja
    std::string rest = startsWith(lower(url_), "rtsp://") ? url_.substr(7) : url_;
    size_t slash = rest.find('/');
    std::string hostPort = rest.substr(0, slash);
    size_t colon = hostPort.rfind(':');
    if (colon != std::string::npos) {
        host_ = hostPort.substr(0, colon);
        try {
            port_ = std::stoi(hostPort.substr(colon + 1));
        } catch (...) {
            port_ = 554;
        }
    } else {
        host_ = hostPort;
    }
}

RtspClient::~RtspClient() { close(); }

void RtspClient::setInterleavedListener(InterleavedListener l) {
    std::lock_guard<std::mutex> g(stateMutex_);
    interleaved_ = std::move(l);
}

void RtspClient::setConnectionListener(ConnectionListener l) {
    std::lock_guard<std::mutex> g(stateMutex_);
    connectionListener_ = std::move(l);
}

std::string RtspClient::session() const {
    std::lock_guard<std::mutex> g(stateMutex_);
    return session_;
}

void RtspClient::connect() {
    std::string where = host_ + ":" + std::to_string(port_);
    addrinfo hints{};
    hints.ai_family = AF_UNSPEC;
    hints.ai_socktype = SOCK_STREAM;
    addrinfo *res = nullptr;
    int gai = ::getaddrinfo(host_.c_str(), std::to_string(port_).c_str(), &hints, &res);
    if (gai != 0 || res == nullptr) {
        throw RtspException("RTSP server " + where + " nije dostupan: " + gai_strerror(gai), -1);
    }
    std::string error = "nepoznata greška";
    int fd = -1;
    for (addrinfo *a = res; a != nullptr && fd < 0; a = a->ai_next) {
        int s = ::socket(a->ai_family, a->ai_socktype | SOCK_CLOEXEC, a->ai_protocol);
        if (s < 0) {
            error = std::strerror(errno);
            continue;
        }
        int flags = ::fcntl(s, F_GETFL, 0);
        ::fcntl(s, F_SETFL, flags | O_NONBLOCK);
        int rc = ::connect(s, a->ai_addr, a->ai_addrlen);
        if (rc < 0 && errno == EINPROGRESS) {
            pollfd p{s, POLLOUT, 0};
            rc = ::poll(&p, 1, timeoutMs_);
            if (rc == 0) {
                error = "istek roka od " + std::to_string(timeoutMs_) + " ms";
                rc = -1;
            } else if (rc > 0) {
                int soErr = 0;
                socklen_t len = sizeof soErr;
                ::getsockopt(s, SOL_SOCKET, SO_ERROR, &soErr, &len);
                if (soErr != 0) {
                    error = std::strerror(soErr);
                    rc = -1;
                } else {
                    rc = 0;
                }
            } else {
                error = std::strerror(errno);
            }
        } else if (rc < 0) {
            error = std::strerror(errno);
        }
        if (rc == 0) {
            ::fcntl(s, F_SETFL, flags & ~O_NONBLOCK);
            fd = s;
        } else {
            ::close(s);
        }
    }
    ::freeaddrinfo(res);
    if (fd < 0) throw RtspException("RTSP server " + where + " nije dostupan: " + error, -1);
    int one = 1;
    ::setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
    int rcv = 1 << 20;
    ::setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &rcv, sizeof rcv);
    fd_ = fd;
    reader_ = std::thread(&RtspClient::readLoop, this);
}

std::string RtspClient::describe() {
    RtspResponse r = request("DESCRIBE", url_, {"Accept: application/sdp"});
    const std::string &sdp = r.body;
    if (sdp.find("MP2T/90000") == std::string::npos && !std::regex_search(sdp, std::regex("m=video \\d+ RTP/AVP 33"))) {
        throw RtspException("SDP ne opisuje MPEG-TS (MP2T) tok", 415);
    }
    std::string base = r.header("Content-Base");
    if (base.empty()) base = url_;
    if (base.back() != '/') base += "/";
    std::string control;
    bool inMedia = false;
    size_t start = 0;
    while (start <= sdp.size()) {
        size_t nl = sdp.find('\n', start);
        std::string line = trim(sdp.substr(start, nl == std::string::npos ? std::string::npos : nl - start));
        if (startsWith(line, "m=")) inMedia = true;
        if (inMedia && startsWith(line, "a=control:")) control = trim(line.substr(10));
        if (nl == std::string::npos) break;
        start = nl + 1;
    }
    if (control.empty() || control == "*") controlUrl_ = url_;
    else if (startsWith(lower(control), "rtsp://")) controlUrl_ = control;
    else controlUrl_ = base + control;
    return sdp;
}

void RtspClient::setupInterleaved() { setup("Transport: RTP/AVP/TCP;unicast;interleaved=0-1"); }

void RtspClient::setupUdp(int clientRtpPort) {
    setup("Transport: RTP/AVP;unicast;client_port=" + std::to_string(clientRtpPort) + "-"
          + std::to_string(clientRtpPort + 1));
}

void RtspClient::setup(const std::string &transport) {
    if (controlUrl_.empty()) describe();
    RtspResponse r = request("SETUP", controlUrl_, {transport});
    std::string s = r.header("Session");
    if (s.empty()) throw RtspException("SETUP bez Session zaglavlja", r.status);
    std::vector<std::string> parts;
    size_t from = 0;
    while (true) {
        size_t semi = s.find(';', from);
        parts.push_back(trim(s.substr(from, semi == std::string::npos ? std::string::npos : semi - from)));
        if (semi == std::string::npos) break;
        from = semi + 1;
    }
    {
        std::lock_guard<std::mutex> g(stateMutex_);
        session_ = parts[0];
    }
    for (const std::string &p : parts) {
        std::string lp = lower(p);
        if (startsWith(lp, "timeout=")) {
            try {
                sessionTimeoutSec_ = std::stoi(lp.substr(8));
            } catch (...) {
            }
        }
    }
}

void RtspClient::play() { request("PLAY", url_, {"Range: npt=now-"}); }

void RtspClient::keepAlive() { request("GET_PARAMETER", url_); }

RtspResponse RtspClient::request(const std::string &method, const std::string &url,
                                 const std::initializer_list<std::string> &headers) {
    std::lock_guard<std::mutex> one(requestMutex_);
    if (fd_ < 0 || closed_) throw RtspException("RTSP veza nije otvorena", -1);
    int seq = cseq_++;
    std::string sess = session();
    std::string msg = method + " " + url + " RTSP/1.0\r\nCSeq: " + std::to_string(seq) + "\r\nUser-Agent: M11-IPTV/1.0\r\n";
    if (!sess.empty()) msg += "Session: " + sess + "\r\n";
    for (const std::string &h : headers) msg += h + "\r\n";
    msg += "\r\n";
    {
        std::lock_guard<std::mutex> w(writeMutex_);
        size_t sent = 0;
        while (sent < msg.size()) {
            ssize_t n = ::send(fd_, msg.data() + sent, msg.size() - sent, MSG_NOSIGNAL);
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) throw RtspException(method + ": slanje nije uspelo: " + std::strerror(errno), -1);
            sent += size_t(n);
        }
    }
    auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeoutMs_);
    std::unique_lock<std::mutex> lock(stateMutex_);
    while (true) {
        if (!responsesCv_.wait_until(lock, deadline, [this] { return !responses_.empty(); })) {
            throw RtspException(method + ": istek roka od " + std::to_string(timeoutMs_) + " ms", 408);
        }
        Item item = std::move(responses_.front());
        responses_.pop_front();
        if (item.error) {
            responses_.push_front(item); // veza je prekinuta: i sledeći zahtevi odmah dobijaju grešku
            throw RtspException(method + ": veza prekinuta (" + item.message + ")", -1);
        }
        const RtspResponse &r = item.response;
        if (r.cseq() != seq) continue; // zakasneli odgovor na raniji zahtev
        lock.unlock();
        diag_.i(kTag, method + " " + url + " → " + std::to_string(r.status) + " " + r.reason);
        if (r.status != 200) throw RtspException(method + " → " + std::to_string(r.status) + " " + r.reason, r.status);
        return r;
    }
}

void RtspClient::push(Item item) {
    {
        std::lock_guard<std::mutex> g(stateMutex_);
        responses_.push_back(std::move(item));
    }
    responsesCv_.notify_all();
}

void RtspClient::readLoop() {
    SocketInput in(fd_);
    std::vector<uint8_t> frame(65536);
    try {
        while (true) {
            uint8_t b = in.byte();
            if (b == '$') {
                int ch = in.byte();
                int len = in.byte() << 8;
                len |= in.byte();
                in.fully(frame.data(), size_t(len));
                InterleavedListener l;
                {
                    std::lock_guard<std::mutex> g(stateMutex_);
                    l = interleaved_;
                }
                if (l) l(ch, frame.data(), len);
                continue;
            }
            std::string head(1, char(b));
            while (true) {
                head.push_back(char(in.byte()));
                size_t n = head.size();
                if (n >= 4 && head.compare(n - 4, 4, "\r\n\r\n") == 0) break;
                if (n > 32'768) throw std::runtime_error("predugačko RTSP zaglavlje");
            }
            std::vector<std::string> lines;
            size_t from = 0;
            while (from < head.size()) {
                size_t e = head.find("\r\n", from);
                if (e == std::string::npos) e = head.size();
                lines.push_back(head.substr(from, e - from));
                from = e + 2;
            }
            const std::string &statusLine = lines[0];
            size_t sp1 = statusLine.find(' ');
            if (sp1 == std::string::npos || !startsWith(statusLine, "RTSP/")) continue; // zahtev servera
            size_t sp2 = statusLine.find(' ', sp1 + 1);
            Item item{false, "", {}};
            try {
                item.response.status = std::stoi(statusLine.substr(sp1 + 1, sp2 == std::string::npos ? std::string::npos
                                                                                                    : sp2 - sp1 - 1));
            } catch (...) {
                continue;
            }
            item.response.reason = sp2 == std::string::npos ? "" : statusLine.substr(sp2 + 1);
            for (size_t i = 1; i < lines.size(); i++) {
                size_t c = lines[i].find(':');
                if (c != std::string::npos && c > 0) {
                    item.response.headers[lower(trim(lines[i].substr(0, c)))] = trim(lines[i].substr(c + 1));
                }
            }
            std::string cl = item.response.header("Content-Length");
            if (!cl.empty()) {
                size_t n = size_t(std::stoul(trim(cl)));
                std::string body(n, '\0');
                in.fully(reinterpret_cast<uint8_t *>(&body[0]), n);
                item.response.body = std::move(body);
            }
            push(std::move(item));
        }
    } catch (const std::exception &e) {
        push(Item{true, e.what(), {}});
        if (!closed_) {
            diag_.w(kTag, "veza sa " + host_ + " zatvorena: " + e.what());
            ConnectionListener l;
            {
                std::lock_guard<std::mutex> g(stateMutex_);
                l = connectionListener_;
            }
            if (l) l(e.what()); // ne sme sinhrono da poziva close() (nit čitanja ne može da čeka sebe)
        }
    }
}

void RtspClient::close() {
    if (fd_ < 0) {
        closed_ = true;
        return;
    }
    if (closed_) return;
    if (!session().empty()) {
        try {
            request("TEARDOWN", url_);
        } catch (const std::exception &e) {
            diag_.w(kTag, std::string("TEARDOWN nije uspeo: ") + e.what());
        }
    }
    closed_ = true;
    ::shutdown(fd_, SHUT_RDWR); // budi nit čitanja (recv vraća 0)
    if (reader_.joinable()) {
        if (reader_.get_id() == std::this_thread::get_id()) {
            diag_.e(kTag, "close() pozvan iz niti čitanja – nit se odvaja, soket ostaje otvoren");
            reader_.detach();
            return;
        }
        reader_.join();
    }
    ::close(fd_);
    fd_ = -1;
}

} // namespace m11
