// CRC-32/MPEG-2 za PSI sekcije (polinom 0x04C11DB7, početna vrednost 0xFFFFFFFF, bez refleksije).
#pragma once

#include <cstdint>

namespace m11::ts {

uint32_t crc32Mpeg(const uint8_t *data, int len);

/** Sekcija sa uključenim CRC_32 poljem je ispravna ako CRC preko cele sekcije daje 0. */
inline bool crc32MpegValid(const uint8_t *section, int len) { return crc32Mpeg(section, len) == 0; }

} // namespace m11::ts
