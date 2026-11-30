// Pokretač C++ testova: m11native_tests [--server HOST] [deo_imena_testa]
#include "test.h"

#include <chrono>
#include <cstdio>
#include <exception>
#include <map>

namespace m11test {

namespace {
std::map<std::string, std::string> &options() {
    static std::map<std::string, std::string> o;
    return o;
}
} // namespace

std::vector<Case> &registry() {
    static std::vector<Case> r;
    return r;
}

void fail(const char *file, int line, const std::string &message) {
    std::ostringstream os;
    os << file << ":" << line << ": " << message;
    throw Failure{os.str()};
}

std::string option(const std::string &name, const std::string &fallback) {
    auto it = options().find(name);
    return it != options().end() ? it->second : fallback;
}

} // namespace m11test

int main(int argc, char **argv) {
    std::string filter;
    for (int i = 1; i < argc; i++) {
        std::string a = argv[i];
        if (a.rfind("--", 0) == 0 && i + 1 < argc) {
            m11test::options()[a.substr(2)] = argv[++i];
        } else {
            filter = a;
        }
    }
    int passed = 0, failed = 0, skipped = 0;
    for (const auto &c : m11test::registry()) {
        if (!filter.empty() && std::string(c.name).find(filter) == std::string::npos) continue;
        auto start = std::chrono::steady_clock::now();
        try {
            c.fn();
            auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start);
            std::printf("[  OK  ] %s (%lld ms)\n", c.name, static_cast<long long>(ms.count()));
            passed++;
        } catch (const m11test::Skipped &s) {
            std::printf("[ SKIP ] %s: %s\n", c.name, s.reason.c_str());
            skipped++;
        } catch (const m11test::Failure &f) {
            std::printf("[ FAIL ] %s\n         %s\n", c.name, f.message.c_str());
            failed++;
        } catch (const std::exception &e) {
            std::printf("[ FAIL ] %s\n         izuzetak: %s\n", c.name, e.what());
            failed++;
        }
        std::fflush(stdout);
    }
    std::printf("\nC++ TESTOVI: %d prošlo, %d palo, %d preskočeno\n", passed, failed, skipped);
    return failed == 0 ? 0 : 1;
}
