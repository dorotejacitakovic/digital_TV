#include "Services.h"

#include "m11/json/Json.h"
#include "m11/platform/Http.h"

#include <algorithm>

namespace m11 {

void ServiceCatalog::replace(std::vector<Service> list) {
    std::stable_sort(list.begin(), list.end(), [](const Service &a, const Service &b) { return a.number < b.number; });
    services_ = std::move(list);
    loaded_ = true;
}

const Service *ServiceCatalog::byId(const std::string &id) const {
    for (const auto &s : services_)
        if (s.id == id) return &s;
    return nullptr;
}

const Service *ServiceCatalog::byNumber(int number) const {
    for (const auto &s : services_)
        if (s.number == number) return &s;
    return nullptr;
}

const Service *ServiceCatalog::first() const { return services_.empty() ? nullptr : &services_.front(); }

const Service *ServiceCatalog::adjacent(const Service *from, int direction) const {
    if (services_.empty()) return nullptr;
    int n = int(services_.size());
    int idx = -1;
    if (from != nullptr) {
        for (int i = 0; i < n; i++)
            if (services_[size_t(i)].id == from->id) idx = i;
    }
    if (idx < 0) { // polazni servis više nije u katalogu: prvi veći/manji broj
        int num = from == nullptr ? 0 : from->number;
        if (direction > 0) {
            for (const auto &s : services_)
                if (s.number > num) return &s;
            return &services_.front();
        }
        for (int i = n - 1; i >= 0; i--)
            if (services_[size_t(i)].number < num) return &services_[size_t(i)];
        return &services_.back();
    }
    int next = ((idx + (direction > 0 ? 1 : -1)) % n + n) % n;
    return &services_[size_t(next)];
}

RestClient::RestClient(std::string baseUrl, int timeoutMs, Diag &diag)
        : baseUrl_(std::move(baseUrl)), timeoutMs_(timeoutMs), diag_(diag) {
    while (!baseUrl_.empty() && baseUrl_.back() == '/') baseUrl_.pop_back();
}

std::vector<Service> RestClient::fetchServices() {
    std::string body = httpGet(baseUrl_ + "/api/services", timeoutMs_);
    try {
        json::Value root = json::parse(body);
        if (!root.isArray()) throw std::invalid_argument("očekivan niz servisa");
        std::vector<Service> out;
        for (const json::Value &m : root.items) {
            Service s;
            s.id = m.reqStr("id");
            s.number = int(m.reqLong("number"));
            s.name = m.reqStr("name");
            const json::Value *pn = m.get("programNumber");
            s.programNumber = pn && pn->type == json::Value::Type::Number ? int(pn->number) : -1;
            const json::Value *streams = m.get("streams");
            if (streams) {
                for (Quality q : {Quality::Low, Quality::Medium, Quality::High}) {
                    s.locators[size_t(q)] = streams->str(qualityName(q));
                }
            }
            out.push_back(std::move(s));
        }
        diag_.i("REST", "katalog: " + std::to_string(out.size()) + " servisa");
        return out;
    } catch (const std::invalid_argument &e) {
        throw std::runtime_error(std::string("Neispravan odgovor /api/services: ") + e.what());
    }
}

std::vector<EpgEvent> RestClient::fetchEpg(int64_t fromUtcMs, int64_t toUtcMs) {
    std::string body = httpGet(baseUrl_ + "/api/epg?from=" + formatIsoUtc(fromUtcMs) + "&to=" + formatIsoUtc(toUtcMs),
                               timeoutMs_);
    try {
        json::Value root = json::parse(body);
        if (!root.isArray()) throw std::invalid_argument("očekivan niz emisija");
        std::vector<EpgEvent> out;
        out.reserve(root.items.size());
        for (const json::Value &m : root.items) {
            EpgEvent e;
            e.id = m.reqStr("id");
            e.serviceId = m.reqStr("serviceId");
            e.title = m.reqStr("title");
            e.startUtcMs = parseIsoUtc(m.reqStr("start"));
            e.endUtcMs = parseIsoUtc(m.reqStr("end"));
            const json::Value *d = m.get("description");
            if (d && d->type == json::Value::Type::String) e.description = d->string;
            const json::Value *img = m.get("image");
            if (img && img->type == json::Value::Type::String) e.image = img->string;
            out.push_back(std::move(e));
        }
        diag_.i("REST", "EPG: " + std::to_string(out.size()) + " emisija");
        return out;
    } catch (const std::invalid_argument &e) {
        throw std::runtime_error(std::string("Neispravan odgovor /api/epg: ") + e.what());
    }
}

} // namespace m11
