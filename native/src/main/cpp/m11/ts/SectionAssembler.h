// Sastavlja PSI sekcije iz TS paketa jednog PID-a (FR-038.02, FR-039.02): pointer_field, sekcije kroz više
// paketa, više sekcija u jednom paketu, stuffing 0xFF. Pri prekidu continuity_counter-a nedovršena sekcija se
// odbacuje. C++ port m11.core.ts.SectionAssembler.
#pragma once

#include <cstdint>
#include <functional>
#include <vector>

namespace m11::ts {

class SectionAssembler {
public:
    /** Kompletna sekcija (od table_id do CRC_32 uključno). */
    using Sink = std::function<void(const uint8_t *section, int length)>;

    explicit SectionAssembler(Sink sink);

    int ccErrors() const { return ccErrors_; }

    void reset();

    /** Jedan TS paket na b[o .. o+188). */
    void push(const uint8_t *b, int o);

private:
    static constexpr int kMaxSection = 4096; // PAT/PMT najviše 1024 B, privatne sekcije do 4096

    void append(const uint8_t *b, int off, int len);
    void drain();

    Sink sink_;
    std::vector<uint8_t> buf_;
    int fill_ = 0;
    bool collecting_ = false;
    int lastCc_ = -1;
    int ccErrors_ = 0;
};

} // namespace m11::ts
