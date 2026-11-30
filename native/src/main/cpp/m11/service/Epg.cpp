#include "Epg.h"

#include <algorithm>
#include <cstdio>
#include <stdexcept>

namespace m11 {

void EpgManager::replace(const std::vector<EpgEvent> &events, int64_t nowUtcMs) {
    std::map<std::string, std::vector<EpgEvent>> m;
    for (const EpgEvent &e : events) m[e.serviceId].push_back(e);
    for (auto &kv : m) {
        std::stable_sort(kv.second.begin(), kv.second.end(),
                         [](const EpgEvent &a, const EpgEvent &b) { return a.startUtcMs < b.startUtcMs; });
    }
    byService_ = std::move(m);
    lastSuccessUtcMs_ = nowUtcMs;
    stale_ = false;
}

bool EpgManager::needsRefresh(int64_t nowUtcMs, int64_t maxAgeMs) const {
    return lastSuccessUtcMs_ < 0 || stale_ || nowUtcMs - lastSuccessUtcMs_ > maxAgeMs;
}

std::vector<EpgEvent> EpgManager::events(const std::string &serviceId, int64_t fromUtcMs, int64_t toUtcMs) const {
    std::vector<EpgEvent> out;
    auto it = byService_.find(serviceId);
    if (it == byService_.end()) return out;
    for (const EpgEvent &e : it->second)
        if (e.endUtcMs > fromUtcMs && e.startUtcMs < toUtcMs) out.push_back(e);
    return out;
}

NowNext EpgManager::nowNext(const std::string &serviceId, int64_t nowUtcMs) const {
    NowNext nn;
    nn.stale = stale_;
    auto it = byService_.find(serviceId);
    if (it == byService_.end()) return nn;
    for (const EpgEvent &e : it->second) {
        if (e.isOnAir(nowUtcMs)) nn.now = e;
        else if (e.startUtcMs > nowUtcMs && !nn.next) nn.next = e;
    }
    return nn;
}

int64_t EpgManager::nextChangeUtcMs(int64_t nowUtcMs) const {
    int64_t best = -1;
    for (const auto &kv : byService_) {
        for (const EpgEvent &e : kv.second) {
            int64_t t = e.isOnAir(nowUtcMs) ? e.endUtcMs : (e.startUtcMs > nowUtcMs ? e.startUtcMs : -1);
            if (t > nowUtcMs && (best < 0 || t < best)) best = t;
        }
    }
    return best;
}

namespace {
// Broj dana od 1970-01-01 za građanski datum (proleptički gregorijanski kalendar; H. Hinnant, „days_from_civil“).
int64_t daysFromCivil(int64_t y, unsigned m, unsigned d) {
    y -= m <= 2;
    const int64_t era = (y >= 0 ? y : y - 399) / 400;
    const unsigned yoe = unsigned(y - era * 400);
    const unsigned doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
    const unsigned doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    return era * 146097 + int64_t(doe) - 719468;
}

void civilFromDays(int64_t z, int64_t &y, unsigned &m, unsigned &d) {
    z += 719468;
    const int64_t era = (z >= 0 ? z : z - 146096) / 146097;
    const unsigned doe = unsigned(z - era * 146097);
    const unsigned yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    y = int64_t(yoe) + era * 400;
    const unsigned doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    const unsigned mp = (5 * doy + 2) / 153;
    d = doy - (153 * mp + 2) / 5 + 1;
    m = mp < 10 ? mp + 3 : mp - 9;
    y += m <= 2;
}
} // namespace

int64_t parseIsoUtc(const std::string &s) {
    int y = 0, mo = 0, d = 0, h = 0, mi = 0, sec = 0, consumed = 0;
    if (std::sscanf(s.c_str(), "%4d-%2d-%2dT%2d:%2d:%2d%n", &y, &mo, &d, &h, &mi, &sec, &consumed) < 6 || consumed < 19) {
        throw std::invalid_argument("neispravno vreme: " + s);
    }
    int64_t ms = 0;
    size_t p = size_t(consumed);
    if (p < s.size() && s[p] == '.') { // delovi sekunde: prve tri cifre su ms
        int scale = 100;
        for (p++; p < s.size() && s[p] >= '0' && s[p] <= '9'; p++) {
            if (scale > 0) ms += (s[p] - '0') * scale;
            scale /= 10;
        }
    }
    if (p >= s.size() || (s[p] != 'Z' && s[p] != 'z')) throw std::invalid_argument("vreme nije u UTC-u: " + s);
    if (mo < 1 || mo > 12 || d < 1 || d > 31) throw std::invalid_argument("neispravan datum: " + s);
    int64_t days = daysFromCivil(y, unsigned(mo), unsigned(d));
    return ((days * 24 + h) * 60 + mi) * 60'000 + int64_t(sec) * 1000 + ms;
}

std::string formatIsoUtc(int64_t utcMs) {
    int64_t secs = utcMs >= 0 ? utcMs / 1000 : (utcMs - 999) / 1000;
    int64_t days = secs >= 0 ? secs / 86400 : (secs - 86399) / 86400;
    int64_t rem = secs - days * 86400;
    int64_t y;
    unsigned m, d;
    civilFromDays(days, y, m, d);
    char buf[32];
    std::snprintf(buf, sizeof buf, "%04lld-%02u-%02uT%02lld:%02lld:%02lldZ", static_cast<long long>(y), m, d,
                  static_cast<long long>(rem / 3600), static_cast<long long>(rem / 60 % 60), static_cast<long long>(rem % 60));
    return buf;
}

} // namespace m11
