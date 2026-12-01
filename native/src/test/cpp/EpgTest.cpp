// MW-03 EPG Manager i ISO-8601 vreme (bez servera). Pokriva FR-020.05, FR-022.01–03, FR-043.02, t. 12.
#include "test.h"

#include "m11/service/Epg.h"

using namespace m11test;
using m11::EpgEvent;
using m11::EpgManager;

namespace {
EpgEvent ev(const std::string &id, const std::string &svc, int64_t start, int64_t end, bool desc = true) {
    EpgEvent e;
    e.id = id;
    e.serviceId = svc;
    e.title = "Emisija " + id;
    e.startUtcMs = start;
    e.endUtcMs = end;
    if (desc) e.description = "Opis " + id;
    return e;
}
} // namespace

TEST(epg_sortsAndFindsNowNextWithGap) {
    EpgManager m;
    // namerno neuređen ulaz; rupa 300–400 na ch3 (FR-020.05, „Nema podataka o programu“)
    m.replace({ev("b", "ch1", 200, 300), ev("a", "ch1", 100, 200), ev("c", "ch3", 100, 300), ev("d", "ch3", 400, 500)}, 0);
    auto l = m.events("ch1", 0, 1'000);
    CHECK_EQ(l.size(), size_t(2));
    CHECK_EQ(l[0].id, std::string("a"));
    m11::NowNext nn = m.nowNext("ch1", 150);
    CHECK(nn.now && nn.now->id == "a"); // početak ≤ sada < kraj (FR-022.01)
    CHECK(nn.next && nn.next->id == "b");
    CHECK(m.nowNext("ch1", 200).now->id == "b"); // granica pripada sledećoj emisiji
    m11::NowNext gap = m.nowNext("ch3", 350);
    CHECK(!gap.now);
    CHECK(gap.next && gap.next->id == "d");
    CHECK(!m.nowNext("ch9", 150).now);
    CHECK_EQ(m.events("ch1", 250, 260).size(), size_t(1)); // samo emisije koje se preklapaju sa intervalom
}

TEST(epg_staleAndRefreshAge) {
    EpgManager m;
    CHECK(m.needsRefresh(0, 300'000)); // nema podataka
    m.replace({ev("a", "ch1", 0, 100)}, 1'000);
    CHECK(!m.needsRefresh(1'000 + 300'000, 300'000));
    CHECK(m.needsRefresh(1'000 + 300'001, 300'000)); // stariji od 5 min (t. 12)
    m.markStale();
    CHECK(m.isStale() && m.hasData());
    CHECK(m.nowNext("ch1", 50).stale); // „podaci možda nisu ažurni“ (FR-043.02)
    CHECK(m.needsRefresh(1'000, 300'000));
}

TEST(epg_nextChangeIsEndOfCurrentOrNextStart) {
    EpgManager m;
    m.replace({ev("a", "ch1", 100, 200), ev("b", "ch2", 150, 400)}, 0);
    CHECK_EQ(m.nextChangeUtcMs(120), int64_t(150)); // početak emisije na ch2
    CHECK_EQ(m.nextChangeUtcMs(160), int64_t(200)); // kraj tekuće na ch1 (FR-022.03)
    CHECK_EQ(m.nextChangeUtcMs(500), int64_t(-1));
}

TEST(epg_isoUtcRoundTrip) {
    CHECK_EQ(m11::parseIsoUtc("1970-01-01T00:00:00Z"), int64_t(0));
    CHECK_EQ(m11::parseIsoUtc("2026-12-03T08:00:00Z"), int64_t(1796284800000));
    CHECK_EQ(m11::parseIsoUtc("2026-12-03T08:00:00.250Z"), int64_t(1796284800250));
    CHECK_EQ(m11::formatIsoUtc(1796284800250), std::string("2026-12-03T08:00:00Z"));
    CHECK_EQ(m11::formatIsoUtc(m11::parseIsoUtc("2028-02-29T23:59:59Z")), std::string("2028-02-29T23:59:59Z"));
    bool threw = false;
    try {
        m11::parseIsoUtc("2026-12-03 08:00");
    } catch (const std::invalid_argument &) {
        threw = true;
    }
    CHECK(threw);
}

TEST(epg_keepsShowImage) {
    EpgManager m;
    EpgEvent a = ev("a", "ch1", 100, 200);
    a.image = "http://10.0.2.2:8080/images/ch1.jpg";
    m.replace({a, ev("b", "ch1", 200, 300)}, 0);
    m11::NowNext nn = m.nowNext("ch1", 150);
    CHECK(nn.now && nn.now->image && *nn.now->image == "http://10.0.2.2:8080/images/ch1.jpg");
    CHECK(nn.next && !nn.next->image); // emisija bez slike
}
