#include "SynthTs.h"

#include "m11/ts/Crc32Mpeg.h"
#include "m11/ts/TsPacket.h"

#include <algorithm>
#include <cstring>

namespace m11test {

using m11::ts::kPacketSize;

Bytes SynthTs::section(int tableId, int idExt, int version, const Bytes &body) {
    int len = 5 + int(body.size()) + 4;
    Bytes s(size_t(3 + len));
    s[0] = uint8_t(tableId);
    s[1] = uint8_t(0xB0 | (len >> 8));
    s[2] = uint8_t(len);
    s[3] = uint8_t(idExt >> 8);
    s[4] = uint8_t(idExt);
    s[5] = uint8_t(0xC1 | (version << 1));
    s[6] = 0;
    s[7] = 0;
    std::copy(body.begin(), body.end(), s.begin() + 8);
    uint32_t crc = m11::ts::crc32Mpeg(s.data(), int(s.size()) - 4);
    size_t n = s.size();
    s[n - 4] = uint8_t(crc >> 24);
    s[n - 3] = uint8_t(crc >> 16);
    s[n - 2] = uint8_t(crc >> 8);
    s[n - 1] = uint8_t(crc);
    return s;
}

Bytes SynthTs::patSection(int version) {
    return section(0x00, 1, version, {0, uint8_t(kProgram), uint8_t(0xE0 | (kPmtPid >> 8)), uint8_t(kPmtPid & 0xFF)});
}

Bytes SynthTs::pmtSection(int version, int descriptorBytes) {
    Bytes b;
    b.push_back(uint8_t(0xE0 | (kVideoPid >> 8)));
    b.push_back(uint8_t(kVideoPid));
    b.push_back(0xF0);
    b.push_back(0);
    b.push_back(0x1B);
    b.push_back(uint8_t(0xE0 | (kVideoPid >> 8)));
    b.push_back(uint8_t(kVideoPid));
    b.push_back(uint8_t(0xF0 | (descriptorBytes >> 8)));
    b.push_back(uint8_t(descriptorBytes));
    for (int i = 0; i < descriptorBytes; i++) b.push_back(i % 2 == 0 ? 0x05 : 0x00); // proizvoljni deskriptori
    b.push_back(0x0F);
    b.push_back(uint8_t(0xE0 | (kAudioPid >> 8)));
    b.push_back(uint8_t(kAudioPid));
    b.push_back(0xF0);
    b.push_back(0);
    return section(0x02, kProgram, version, b);
}

void SynthTs::header(uint8_t *p, int pid, bool pusi, bool af) {
    p[0] = 0x47;
    p[1] = uint8_t((pusi ? 0x40 : 0) | (pid >> 8));
    p[2] = uint8_t(pid);
    p[3] = uint8_t((af ? 0x30 : 0x10) | (cc_[pid]++ & 0x0F));
}

Bytes SynthTs::packetizeSection(int pid, const Bytes &sec) {
    Bytes out;
    size_t pos = 0;
    bool first = true;
    while (pos < sec.size()) {
        uint8_t p[kPacketSize];
        std::memset(p, 0xFF, sizeof p);
        header(p, pid, first, false);
        int o = 4;
        if (first) p[o++] = 0;
        size_t n = std::min(size_t(kPacketSize - o), sec.size() - pos);
        std::memcpy(p + o, sec.data() + pos, n);
        pos += n;
        first = false;
        out.insert(out.end(), p, p + kPacketSize);
    }
    return out;
}

Bytes SynthTs::videoFrame(int64_t pts, bool key, int packets) {
    Bytes out;
    for (int i = 0; i < packets; i++) {
        uint8_t p[kPacketSize] = {};
        int o;
        if (i == 0) {
            header(p, kVideoPid, true, true);
            p[4] = 7; // AF dužina
            p[5] = uint8_t(0x10 | (key ? 0x40 : 0));
            int64_t pcr = pts;
            p[6] = uint8_t(pcr >> 25);
            p[7] = uint8_t(pcr >> 17);
            p[8] = uint8_t(pcr >> 9);
            p[9] = uint8_t(pcr >> 1);
            p[10] = uint8_t(((pcr & 1) << 7) | 0x7E);
            p[11] = 0;
            o = 12;
            const uint8_t pes[] = {0, 0, 1, 0xE0, 0, 0, 0x80, 0x80, 5,
                                   uint8_t(0x21 | ((pts >> 29) & 0x0E)), uint8_t(pts >> 22),
                                   uint8_t(((pts >> 14) & 0xFE) | 1), uint8_t(pts >> 7),
                                   uint8_t(((pts << 1) & 0xFE) | 1)};
            std::memcpy(p + o, pes, sizeof pes);
            o += int(sizeof pes);
        } else {
            header(p, kVideoPid, false, false);
            o = 4;
        }
        int64_t s = serial++;
        for (int k = 0; k < 8; k++) p[o + k] = uint8_t(s >> (56 - 8 * k));
        out.insert(out.end(), p, p + kPacketSize);
    }
    return out;
}

Bytes SynthTs::stream(int64_t firstFrame, int frames, int packetsPerFrame) {
    Bytes out;
    for (int64_t f = firstFrame; f < firstFrame + frames; f++) {
        if (f % 5 == 0) {
            append(out, packetizeSection(0, patSection(0)));
            append(out, packetizeSection(kPmtPid, pmtSection(0, 0)));
        }
        append(out, videoFrame(90'000 + f * 3600, f % 25 == 0, packetsPerFrame));
    }
    return out;
}

} // namespace m11test
