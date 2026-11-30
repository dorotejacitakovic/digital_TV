// C++ port Crc32MpegTest.
#include "SynthTs.h"
#include "test.h"

#include "m11/ts/Crc32Mpeg.h"

#include <cstring>

using namespace m11test;

TEST(crc_knownCheckValue) {
    const char *d = "123456789";
    CHECK_EQ(m11::ts::crc32Mpeg(reinterpret_cast<const uint8_t *>(d), int(std::strlen(d))), 0x0376E6E7u);
}

TEST(crc_sectionWithCrcValidates) {
    Bytes s = SynthTs::patSection(3);
    CHECK(m11::ts::crc32MpegValid(s.data(), int(s.size())));
    s[9] ^= 1;
    CHECK(!m11::ts::crc32MpegValid(s.data(), int(s.size())));
}
