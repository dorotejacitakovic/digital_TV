// Polja MPEG-TS zaglavlja (ISO/IEC 13818-1 §2.4.3.2); paket je 188 bajtova, PID 13 bita.
// C++ port m11.core.ts.TsPacket; sve funkcije primaju početak bafera i pomeraj paketa.
#pragma once

#include <cstdint>

namespace m11::ts {

constexpr int kPacketSize = 188;
constexpr int kSync = 0x47;
constexpr int kPidPat = 0x0000;
constexpr int kPidNull = 0x1FFF;

inline bool sync(const uint8_t *b, int o) { return b[o] == kSync; }

inline bool transportError(const uint8_t *b, int o) { return (b[o + 1] & 0x80) != 0; }

inline bool payloadUnitStart(const uint8_t *b, int o) { return (b[o + 1] & 0x40) != 0; }

inline int pid(const uint8_t *b, int o) { return ((b[o + 1] & 0x1F) << 8) | b[o + 2]; }

inline int continuityCounter(const uint8_t *b, int o) { return b[o + 3] & 0x0F; }

inline bool hasAdaptationField(const uint8_t *b, int o) { return (b[o + 3] & 0x20) != 0; }

inline bool hasPayload(const uint8_t *b, int o) { return (b[o + 3] & 0x10) != 0; }

/** Početak payload-a relativno prema o, ili -1 ako payload ne postoji ili je AF neispravan. */
inline int payloadOffset(const uint8_t *b, int o) {
    if (!hasPayload(b, o)) return -1;
    int off = 4;
    if (hasAdaptationField(b, o)) off += 1 + b[o + 4];
    return off < kPacketSize ? off : -1;
}

inline bool hasPcr(const uint8_t *b, int o) {
    return hasAdaptationField(b, o) && b[o + 4] >= 7 && (b[o + 5] & 0x10) != 0;
}

inline bool randomAccessIndicator(const uint8_t *b, int o) {
    return hasAdaptationField(b, o) && b[o + 4] >= 1 && (b[o + 5] & 0x40) != 0;
}

/** PCR baza u 90 kHz (33 bita); ekstenzija od 27 MHz se zanemaruje. */
inline int64_t pcrBase(const uint8_t *b, int o) {
    const uint8_t *p = b + o + 6;
    return (int64_t(p[0]) << 25) | (int64_t(p[1]) << 17) | (int64_t(p[2]) << 9) | (int64_t(p[3]) << 1)
            | (p[4] >> 7);
}

namespace detail {
/** PTS PES paketa čiji je stream_id u [minId, maxId], ako paket započinje takav PES sa PTS-om; inače -1. */
inline int64_t pesPts(const uint8_t *b, int o, int minId, int maxId) {
    if (!payloadUnitStart(b, o)) return -1;
    int po = payloadOffset(b, o);
    if (po < 0 || po + 14 > kPacketSize) return -1;
    const uint8_t *p = b + o + po;
    if (p[0] != 0 || p[1] != 0 || p[2] != 1) return -1;
    int streamId = p[3];
    if (streamId < minId || streamId > maxId) return -1;
    if ((p[7] & 0x80) == 0) return -1; // PTS_DTS_flags: PTS nije prisutan
    const uint8_t *q = p + 9;
    return (int64_t((q[0] >> 1) & 0x07) << 30) | (int64_t(q[1]) << 22) | (int64_t(q[2] >> 1) << 15)
            | (int64_t(q[3]) << 7) | (q[4] >> 1);
}
} // namespace detail

/** PTS (90 kHz) ako paket započinje audio ili video PES (stream_id 0xC0–0xEF) sa PTS-om, inače -1. */
inline int64_t anyPesPts(const uint8_t *b, int o) { return detail::pesPts(b, o, 0xC0, 0xEF); }

/** PTS (90 kHz) ako paket započinje video PES (stream_id 0xE0–0xEF) sa PTS-om, inače -1. */
inline int64_t videoPesPts(const uint8_t *b, int o) { return detail::pesPts(b, o, 0xE0, 0xEF); }

} // namespace m11::ts
