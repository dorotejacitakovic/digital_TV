// PAL ugovor za vreme (MW-13): UTC za EPG, monotono vreme za rokove i nadzor prijema.
// Medijska pozicija je zasebna i određuje se iz PCR-a. C++ port m11.core.platform.Clock.
#pragma once

#include <cstdint>

namespace m11 {

class Clock {
public:
    virtual ~Clock() = default;
    virtual int64_t nowUtcMs() const = 0;
    virtual int64_t monotonicMs() const = 0;

    /** Sistemski sat (std::chrono::system_clock / steady_clock). */
    static const Clock &system();
};

} // namespace m11
