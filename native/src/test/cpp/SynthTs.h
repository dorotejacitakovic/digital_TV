// Generator sintetičkog SPTS-a za jedinične testove (bez FFmpeg-a). C++ port m11.core.SynthTs.
#pragma once

#include <cstdint>
#include <vector>

namespace m11test {

using Bytes = std::vector<uint8_t>;

class SynthTs {
public:
    static constexpr int kPmtPid = 0x1000, kVideoPid = 0x100, kAudioPid = 0x101, kProgram = 101;

    /** Redni broj paketa upisan u payload (za proveru integriteta pri čitanju). */
    int64_t serial = 0;

    static Bytes section(int tableId, int idExt, int version, const Bytes &body);
    static Bytes patSection(int version);
    /** PMT sa video (H.264) i audio (AAC) tokom; descriptorBytes uvećava sekciju (više paketa). */
    static Bytes pmtSection(int version, int descriptorBytes);

    /** Pakuje sekciju u TS pakete (pointer_field 0, stuffing 0xFF). */
    Bytes packetizeSection(int pid, const Bytes &section);

    /** Jedan video kadar: prvi paket nosi PCR (= pts), RAI ako je ključni, PES zaglavlje sa PTS-om. */
    Bytes videoFrame(int64_t pts, bool key, int packets);

    /** Tok od frames kadrova (25 fps, ključni svakih 25), od kadra firstFrame, PAT/PMT na svakih 5 kadrova. */
    Bytes stream(int64_t firstFrame, int frames, int packetsPerFrame);

private:
    void header(uint8_t *p, int pid, bool pusi, bool af);

    int cc_[8192] = {};
};

inline void append(Bytes &out, const Bytes &more) { out.insert(out.end(), more.begin(), more.end()); }

} // namespace m11test
