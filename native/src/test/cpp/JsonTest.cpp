// JSON parser (samo standardna biblioteka) i katalog servisa bez servera.
#include "test.h"

#include "m11/json/Json.h"
#include "m11/service/Services.h"

using namespace m11test;

TEST(json_parsesServicesShape) {
    auto v = m11::json::parse(R"([{"id":"ch1","number":1,"name":"M11 Vesti","programNumber":101,
        "streams":{"LOW":"rtsp://h/ch1/low","MEDIUM":"rtsp://h/ch1/medium"}}, {"id":"x","number":2,"name":"Š \"a\"","b":[true,false,null,-1.5e2]}])");
    CHECK(v.isArray());
    CHECK_EQ(v.items.size(), size_t(2));
    CHECK_EQ(v.items[0].reqStr("name"), std::string("M11 Vesti"));
    CHECK_EQ(v.items[0].reqLong("programNumber"), int64_t(101));
    CHECK_EQ(v.items[0].get("streams")->str("MEDIUM"), std::string("rtsp://h/ch1/medium"));
    CHECK_EQ(v.items[1].reqStr("name"), std::string("Š \"a\"")); // Š → UTF-8
    const m11::json::Value *b = v.items[1].get("b");
    CHECK(b && b->items.size() == 4 && b->items[0].boolean && b->items[2].isNull());
    CHECK_EQ(b->items[3].number, -150.0);
}

TEST(json_rejectsMalformed) {
    bool threw = false;
    try {
        m11::json::parse("[1, 2");
    } catch (const std::invalid_argument &) {
        threw = true;
    }
    CHECK(threw);
}

TEST(catalog_circularZappingAndNumbers) {
    m11::ServiceCatalog c;
    std::vector<m11::Service> l(3);
    l[0].id = "ch3"; l[0].number = 3;
    l[1].id = "ch1"; l[1].number = 1;
    l[2].id = "ch2"; l[2].number = 2;
    c.replace(l);
    CHECK_EQ(c.first()->id, std::string("ch1"));
    CHECK_EQ(c.adjacent(c.byId("ch3"), +1)->id, std::string("ch1")); // 1 → 2 → 3 → 1 (FR-008)
    CHECK_EQ(c.adjacent(c.byId("ch1"), -1)->id, std::string("ch3")); // FR-009
    CHECK_EQ(c.adjacent(nullptr, +1)->id, std::string("ch1"));
    CHECK(c.byNumber(9) == nullptr);
    CHECK_EQ(c.byNumber(2)->id, std::string("ch2"));
}
