// MW-03 EPG Manager: programsko vreme, tekuća/sledeća emisija i vodič (API 9.3). Emisije se povezuju sa
// servisima po identitetu (FR-020.02) i ređaju po početku (FR-020.05); tekuća: početak ≤ sada < kraj (FR-022.01).
// Koristi se samo iz niti middleware-a. C++ port m11.core.service.EpgManager i m11.core.model.EpgEvent.
#pragma once

#include <cstdint>
#include <map>
#include <optional>
#include <string>
#include <vector>

namespace m11 {

/** Emisija (API 9.8 EpgEvent); vremena su UTC u ms. */
struct EpgEvent {
    std::string id;
    std::string serviceId;
    std::string title;
    int64_t startUtcMs = 0;
    int64_t endUtcMs = 0;
    /** Opis; prazan ako ga nema („Opis nije dostupan“). */
    std::optional<std::string> description;
    /** Adresa slike emisije; prazno ako emisija nema sliku. */
    std::optional<std::string> image;

    bool isOnAir(int64_t utcMs) const { return startUtcMs <= utcMs && utcMs < endUtcMs; }
};

/** Tekuća i sledeća emisija; stale = podaci možda nisu ažurni (FR-043.02). */
struct NowNext {
    std::optional<EpgEvent> now;
    std::optional<EpgEvent> next;
    bool stale = false;
};

class EpgManager {
public:
    void replace(const std::vector<EpgEvent> &events, int64_t nowUtcMs);
    /** REST nije uspeo: postojeći podaci ostaju, uz oznaku da možda nisu ažurni. */
    void markStale() { stale_ = true; }
    bool isStale() const { return stale_; }
    bool hasData() const { return lastSuccessUtcMs_ >= 0; }
    /** Osvežavanje pri otvaranju vodiča ako su podaci stariji od maxAge (t. 12). */
    bool needsRefresh(int64_t nowUtcMs, int64_t maxAgeMs) const;
    std::vector<EpgEvent> events(const std::string &serviceId, int64_t fromUtcMs, int64_t toUtcMs) const;
    /** FR-022.01/02; rupa u rasporedu daje now = prazno („Nema podataka o programu“). */
    NowNext nowNext(const std::string &serviceId, int64_t nowUtcMs) const;
    /** FR-022.03: trenutak sledeće promene tekuće emisije za bilo koji servis, ili -1. */
    int64_t nextChangeUtcMs(int64_t nowUtcMs) const;

private:
    std::map<std::string, std::vector<EpgEvent>> byService_;
    int64_t lastSuccessUtcMs_ = -1;
    bool stale_ = false;
};

/** ISO-8601 UTC („2026-12-03T08:00:00Z“, opciono sa delovima sekunde) → ms od epohe. @throws std::invalid_argument */
int64_t parseIsoUtc(const std::string &s);
/** ms od epohe → „2026-12-03T08:00:00Z“ (sekunde). */
std::string formatIsoUtc(int64_t utcMs);

} // namespace m11
