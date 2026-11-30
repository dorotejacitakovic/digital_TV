#include "UdpRtpSource.h"

#include <cerrno>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>

#include <netinet/in.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

namespace m11 {

namespace {
int bindUdp(int port) {
    int fd = ::socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    sockaddr_in a{};
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_ANY);
    a.sin_port = htons(uint16_t(port));
    if (::bind(fd, reinterpret_cast<sockaddr *>(&a), sizeof a) < 0) {
        ::close(fd);
        return -1;
    }
    return fd;
}

int localPort(int fd) {
    sockaddr_in a{};
    socklen_t len = sizeof a;
    ::getsockname(fd, reinterpret_cast<sockaddr *>(&a), &len);
    return ntohs(a.sin_port);
}
} // namespace

UdpRtpSource::UdpRtpSource(int port, RtpReceiver &receiver, Diag &diag) : receiver_(receiver), diag_(diag) {
    if (port > 0) {
        fd_ = bindUdp(port);
    } else {
        for (int i = 0; i < 20 && fd_ < 0; i++) { // paran port za RTP
            int fd = bindUdp(0);
            if (fd < 0) break;
            if (localPort(fd) % 2 == 0) fd_ = fd;
            else ::close(fd);
        }
        if (fd_ < 0) fd_ = bindUdp(0);
    }
    if (fd_ < 0) throw std::runtime_error(std::string("UDP port nije dostupan: ") + std::strerror(errno));
    int rcv = 4 << 20;
    ::setsockopt(fd_, SOL_SOCKET, SO_RCVBUF, &rcv, sizeof rcv);
    port_ = localPort(fd_);
    thread_ = std::thread(&UdpRtpSource::loop, this);
}

UdpRtpSource::~UdpRtpSource() { close(); }

void UdpRtpSource::loop() {
    std::vector<uint8_t> buf(65536);
    while (running_) {
        pollfd p{fd_, POLLIN, 0};
        int rc = ::poll(&p, 1, 200); // periodično proverava running_
        if (rc == 0) continue;
        if (rc < 0) {
            if (errno == EINTR) continue;
            if (running_) diag_.w("RTP", std::string("UDP prijem prekinut: ") + std::strerror(errno));
            return;
        }
        ssize_t n = ::recv(fd_, buf.data(), buf.size(), 0);
        if (n < 0) {
            if (errno == EINTR || errno == EAGAIN) continue;
            if (running_) diag_.w("RTP", std::string("UDP prijem prekinut: ") + std::strerror(errno));
            return;
        }
        receiver_.onRtpPacket(buf.data(), 0, int(n));
    }
}

void UdpRtpSource::close() {
    if (!running_.exchange(false)) return;
    if (thread_.joinable()) thread_.join();
    if (fd_ >= 0) ::close(fd_);
    fd_ = -1;
}

} // namespace m11
