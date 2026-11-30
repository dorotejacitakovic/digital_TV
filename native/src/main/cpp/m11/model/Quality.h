// Kvalitet RTP isporuke (HLR-031). Redosled i nazivi su isti kao m11.core.model.Quality (LOW, MEDIUM, HIGH),
// pa se kroz JNI prenosi kao ordinal.
#pragma once

#include <string>

namespace m11 {

enum class Quality { Low = 0, Medium = 1, High = 2 };

inline const char *qualityName(Quality q) {
    switch (q) {
        case Quality::Low: return "LOW";
        case Quality::Medium: return "MEDIUM";
        default: return "HIGH";
    }
}

/** „low“ / „LOW“ … → kvalitet; false ako naziv nije poznat. */
inline bool parseQuality(const std::string &s, Quality &out) {
    std::string u;
    for (char c : s) u += char((c >= 'a' && c <= 'z') ? c - 32 : c);
    if (u == "LOW") out = Quality::Low;
    else if (u == "MEDIUM") out = Quality::Medium;
    else if (u == "HIGH") out = Quality::High;
    else return false;
    return true;
}

} // namespace m11
