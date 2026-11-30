// Servisi (API 9.8 Service), katalog sa kružnim zappingom (MW-02) i REST klijent za katalog (MW-04).
// C++ port m11.core.model.Service, m11.core.service.ServiceManager i RestClient.fetchServices.
#pragma once

#include "Epg.h"
#include "m11/model/Quality.h"
#include "m11/platform/Diag.h"

#include <array>
#include <string>
#include <vector>

namespace m11 {

struct Service {
    std::string id;
    int number = 0;
    std::string name;
    /** program_number koji servis nosi u TS-u (ugovor identiteta REST ↔ PAT/PMT). */
    int programNumber = -1;
    /** RTSP lokatori po kvalitetu (LOW, MEDIUM, HIGH); prazan string = nema lokatora. */
    std::array<std::string, 3> locators;

    const std::string &locator(Quality q) const { return locators[size_t(q)]; }
};

/** Katalog servisa sortiran po broju (FR-006.02, FR-008/009). */
class ServiceCatalog {
public:
    /** Potpuna zamena kataloga (t. 12). */
    void replace(std::vector<Service> list);
    bool isLoaded() const { return loaded_; }
    const std::vector<Service> &services() const { return services_; }
    const Service *byId(const std::string &id) const;
    const Service *byNumber(int number) const;
    /** Podrazumevani servis: najmanji broj. */
    const Service *first() const;
    /** Sledeći (+1) ili prethodni (−1) servis kružno po broju: 1 → 2 → 3 → 1. */
    const Service *adjacent(const Service *from, int direction) const;

private:
    std::vector<Service> services_;
    bool loaded_ = false;
};

/** REST klijent OTT MW servera (SRV-01). */
class RestClient {
public:
    RestClient(std::string baseUrl, int timeoutMs, Diag &diag);
    /** GET /api/services. @throws std::runtime_error (mreža ili neispravan odgovor) */
    std::vector<Service> fetchServices();
    /** GET /api/epg?from=…&to=… (UTC, ISO-8601). @throws std::runtime_error */
    std::vector<EpgEvent> fetchEpg(int64_t fromUtcMs, int64_t toUtcMs);

private:
    std::string baseUrl_;
    int timeoutMs_;
    Diag &diag_;
};

} // namespace m11
