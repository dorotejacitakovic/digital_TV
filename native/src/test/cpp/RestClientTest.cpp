// REST klijent (MW-04) nad simulacionim serverom: veliki EPG odgovori (22 KB – 1 MB) moraju stići potpuni za više
// vremenskih prozora. Regresija: sa HTTP/1.0 + Connection: close na mreži emulatora gubio se poneki bajt.
#include "test.h"

#include "m11/platform/Clock.h"
#include "m11/platform/Http.h"
#include "m11/service/Services.h"

#include <set>

using namespace m11test;

TEST(rest_largeEpgResponsesArriveComplete) {
    std::string h = option("server", "10.0.2.2");
    m11::RestClient rest("http://" + h + ":8080", 4'000, m11::Diag::none());
    size_t serviceCount = 0;
    try {
        serviceCount = rest.fetchServices().size();
    } catch (const std::exception &) {
        SKIP("REST server nije dostupan na " + h + ":8080");
    }
    int64_t now = m11::Clock::system().nowUtcMs();
    for (int i = 0; i < 30; i++) {
        int64_t from = now - 3'600'000 + i * 97'000;
        std::vector<m11::EpgEvent> l;
        try {
            l = rest.fetchEpg(from, from + 25 * 3'600'000LL);
        } catch (const std::exception &e) {
            CHECK_MSG(false, "prozor " << i << ": " << e.what());
        }
        std::set<std::string> services;
        for (const auto &e : l) services.insert(e.serviceId);
        // potpun odgovor: parsira se bez greške i ima emisije za svaki kanal iz kataloga (broj emisija zavisi od EPG-a)
        CHECK_MSG(l.size() >= 2 * serviceCount && services.size() == serviceCount,
                  "prozor " << i << ": " << l.size() << " emisija, " << services.size() << "/" << serviceCount << " kanala");
    }
}
