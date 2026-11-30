#include "PsiTables.h"

#include <cstdio>

namespace m11::ts {

namespace {
std::string hex(const char *fmt, int v) {
    char buf[16];
    std::snprintf(buf, sizeof buf, fmt, v);
    return buf;
}
} // namespace

std::string streamTypeName(int t) {
    switch (t) {
        case 0x01: return "MPEG-1 Video";
        case 0x02: return "MPEG-2 Video";
        case 0x03: return "MPEG-1 Audio";
        case 0x04: return "MPEG-2 Audio";
        case 0x06: return "PES private data";
        case 0x0F: return "AAC (ADTS)";
        case 0x11: return "AAC (LATM)";
        case 0x1B: return "H.264/AVC";
        case 0x24: return "H.265/HEVC";
        case 0x81: return "AC-3";
        case 0x87: return "E-AC-3";
        default: return hex("0x%02X", t);
    }
}

StreamKind streamTypeKind(int t) {
    switch (t) {
        case 0x01: case 0x02: case 0x10: case 0x1B: case 0x24: return StreamKind::Video;
        case 0x03: case 0x04: case 0x0F: case 0x11: case 0x81: case 0x87: return StreamKind::Audio;
        default: return StreamKind::Other;
    }
}

const char *streamKindName(StreamKind k) {
    switch (k) {
        case StreamKind::Video: return "VIDEO";
        case StreamKind::Audio: return "AUDIO";
        default: return "OTHER";
    }
}

std::string PatTable::toString() const {
    std::string s = "PAT v" + std::to_string(version) + " tsid=" + std::to_string(transportStreamId);
    for (const auto &p : programs) {
        s += " [program " + std::to_string(p.programNumber) + " → PMT PID " + hex("0x%04X", p.pmtPid) + "]";
    }
    return s;
}

std::string PmtTable::toString() const {
    std::string s = "PMT v" + std::to_string(version) + " program=" + std::to_string(programNumber) + " PMT PID "
            + hex("0x%04X", pmtPid) + " PCR PID " + hex("0x%04X", pcrPid) + " [";
    for (size_t i = 0; i < streams.size(); i++) {
        const auto &st = streams[i];
        if (i > 0) s += ", ";
        s += "PID " + hex("0x%04X", st.pid) + " " + streamKindName(st.kind()) + " (stream_type "
                + hex("0x%02X", st.streamType) + ", " + st.typeName() + ")";
    }
    return s + "]";
}

} // namespace m11::ts
