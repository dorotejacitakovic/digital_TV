// Potrošač TS paketa izdvojenih iz RTP-a (Timeshift bafer na data putanji, PSI parser na metadata putanji).
// C++ port m11.core.rtp.TsSink.
#pragma once

#include <cstdint>

namespace m11 {

class TsSink {
public:
    virtual ~TsSink() = default;
    /** len je umnožak 188 bajtova; niz se posle povratka ponovo koristi, pa ga potrošač kopira ako ga čuva. */
    virtual void onTs(int64_t routeId, const uint8_t *ts, int off, int len) = 0;
};

} // namespace m11
