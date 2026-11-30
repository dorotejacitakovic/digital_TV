// XC-01 Dijagnostika (NFR-011, NFR-N03): beleži ishode operacija, greške, prelaze stanja i granice bafera.
// Ne menja domensko stanje. Na Androidu implementacija piše u Logcat (tag M11, prefiks „C++:“).
// C++ port m11.core.platform.Diag.
#pragma once

#include <string>

namespace m11 {

class Diag {
public:
    virtual ~Diag() = default;
    virtual void log(char level, const std::string &tag, const std::string &msg) = 0;

    void i(const std::string &tag, const std::string &msg) { log('I', tag, msg); }
    void w(const std::string &tag, const std::string &msg) { log('W', tag, msg); }
    void e(const std::string &tag, const std::string &msg) { log('E', tag, msg); }

    /** Ne beleži ništa (testovi). */
    static Diag &none();
    /** Standardni izlaz: „I/M11-TAG: poruka“ (testovi na uređaju). */
    static Diag &stdoutDiag();
};

} // namespace m11
