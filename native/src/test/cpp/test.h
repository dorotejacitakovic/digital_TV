// Minimalni test okvir (samo standardna biblioteka, TR-N05 b).
//   TEST(ime) { CHECK(uslov); CHECK_EQ(a, b); CHECK_MSG(uslov, "poruka"); }
// Testovi se registruju pri pokretanju; test_main.cpp ih izvršava i vraća broj neuspelih kao izlazni kod.
// SKIP("razlog") preskače test (npr. kad simulacioni server nije dostupan).
#pragma once

#include <sstream>
#include <string>
#include <vector>

namespace m11test {

struct Case {
    const char *name;
    void (*fn)();
};

std::vector<Case> &registry();

struct Registrar {
    Registrar(const char *name, void (*fn)()) { registry().push_back({name, fn}); }
};

struct Failure {
    std::string message;
};

struct Skipped {
    std::string reason;
};

[[noreturn]] void fail(const char *file, int line, const std::string &message);

/** Argumenti komandne linije (npr. --server 10.0.2.2), dostupni testovima. */
std::string option(const std::string &name, const std::string &fallback);

} // namespace m11test

#define TEST(name)                                                    \
    static void name();                                               \
    static const m11test::Registrar name##_registrar(#name, &name);   \
    static void name()

#define CHECK(cond)                                                                   \
    do {                                                                              \
        if (!(cond)) m11test::fail(__FILE__, __LINE__, "CHECK(" #cond ")");           \
    } while (0)

#define CHECK_MSG(cond, msg)                                                          \
    do {                                                                              \
        if (!(cond)) {                                                                \
            std::ostringstream m11_os_;                                               \
            m11_os_ << "CHECK(" #cond "): " << msg;                                   \
            m11test::fail(__FILE__, __LINE__, m11_os_.str());                         \
        }                                                                             \
    } while (0)

#define CHECK_EQ(a, b)                                                                \
    do {                                                                              \
        auto m11_a_ = (a);                                                            \
        auto m11_b_ = (b);                                                            \
        if (!(m11_a_ == m11_b_)) {                                                    \
            std::ostringstream m11_os_;                                               \
            m11_os_ << "CHECK_EQ(" #a ", " #b "): " << m11_a_ << " != " << m11_b_;    \
            m11test::fail(__FILE__, __LINE__, m11_os_.str());                         \
        }                                                                             \
    } while (0)

#define SKIP(reason) throw m11test::Skipped{reason}
