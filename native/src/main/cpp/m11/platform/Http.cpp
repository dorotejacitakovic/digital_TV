#include "Http.h"

#include <cerrno>
#include <cstdlib>
#include <cstring>

#include <fcntl.h>
#include <netdb.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

namespace m11 {

namespace {
/** Zatvara soket pri izlasku iz opsega. */
struct Fd {
    int fd = -1;
    ~Fd() {
        if (fd >= 0) ::close(fd);
    }
};
} // namespace

std::string httpGet(const std::string &url, int timeoutMs) {
    std::string rest = url.compare(0, 7, "http://") == 0 ? url.substr(7) : url;
    size_t slash = rest.find('/');
    std::string hostPort = rest.substr(0, slash);
    std::string path = slash == std::string::npos ? "/" : rest.substr(slash);
    std::string host = hostPort;
    std::string port = "80";
    size_t colon = hostPort.rfind(':');
    if (colon != std::string::npos) {
        host = hostPort.substr(0, colon);
        port = hostPort.substr(colon + 1);
    }
    addrinfo hints{};
    hints.ai_socktype = SOCK_STREAM;
    addrinfo *res = nullptr;
    if (::getaddrinfo(host.c_str(), port.c_str(), &hints, &res) != 0 || res == nullptr) {
        throw HttpException("HTTP server " + hostPort + " nije pronađen", -1);
    }
    Fd s;
    s.fd = ::socket(res->ai_family, res->ai_socktype | SOCK_CLOEXEC, res->ai_protocol);
    if (s.fd < 0) {
        ::freeaddrinfo(res);
        throw HttpException(std::string("soket: ") + std::strerror(errno), -1);
    }
    int flags = ::fcntl(s.fd, F_GETFL, 0);
    ::fcntl(s.fd, F_SETFL, flags | O_NONBLOCK);
    int rc = ::connect(s.fd, res->ai_addr, res->ai_addrlen);
    ::freeaddrinfo(res);
    if (rc < 0 && errno == EINPROGRESS) {
        pollfd p{s.fd, POLLOUT, 0};
        rc = ::poll(&p, 1, timeoutMs) > 0 ? 0 : -1;
        int soErr = 0;
        socklen_t len = sizeof soErr;
        if (rc == 0) ::getsockopt(s.fd, SOL_SOCKET, SO_ERROR, &soErr, &len);
        if (rc != 0 || soErr != 0) {
            throw HttpException("HTTP server " + hostPort + " nije dostupan" + (soErr ? std::string(": ") + std::strerror(soErr) : ""), -1);
        }
    } else if (rc < 0) {
        throw HttpException("HTTP server " + hostPort + " nije dostupan: " + std::strerror(errno), -1);
    }
    ::fcntl(s.fd, F_SETFL, flags & ~O_NONBLOCK);
    timeval tv{timeoutMs / 1000, (timeoutMs % 1000) * 1000};
    ::setsockopt(s.fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
    ::setsockopt(s.fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof tv);
    std::string req = "GET " + path + " HTTP/1.0\r\nHost: " + hostPort
            + "\r\nAccept: application/json\r\nUser-Agent: M11-IPTV/1.0\r\nConnection: close\r\n\r\n";
    if (::send(s.fd, req.data(), req.size(), MSG_NOSIGNAL) != ssize_t(req.size())) {
        throw HttpException("HTTP zahtev nije poslat", -1);
    }
    std::string out;
    char buf[16384];
    while (true) {
        ssize_t n = ::recv(s.fd, buf, sizeof buf, 0);
        if (n == 0) break;
        if (n < 0) {
            if (errno == EINTR) continue;
            throw HttpException(errno == EAGAIN ? "HTTP: istek roka od " + std::to_string(timeoutMs) + " ms"
                                                : std::string("HTTP: ") + std::strerror(errno), -1);
        }
        out.append(buf, size_t(n));
    }
    size_t headEnd = out.find("\r\n\r\n");
    if (headEnd == std::string::npos) throw HttpException("HTTP: nepotpun odgovor", -1);
    size_t sp = out.find(' ');
    int status = sp == std::string::npos ? -1 : std::atoi(out.c_str() + sp + 1);
    if (status != 200) throw HttpException("HTTP " + std::to_string(status) + " za " + path, status);
    return out.substr(headEnd + 4);
}

} // namespace m11
