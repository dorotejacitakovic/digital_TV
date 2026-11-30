#include "Diag.h"

#include <cstdio>
#include <mutex>

namespace m11 {

namespace {
class NoneDiag final : public Diag {
public:
    void log(char, const std::string &, const std::string &) override {}
};

class StdoutDiag final : public Diag {
public:
    void log(char level, const std::string &tag, const std::string &msg) override {
        std::lock_guard<std::mutex> g(mutex_);
        std::printf("%c/M11-%s: %s\n", level, tag.c_str(), msg.c_str());
        std::fflush(stdout);
    }

private:
    std::mutex mutex_;
};
} // namespace

Diag &Diag::none() {
    static NoneDiag d;
    return d;
}

Diag &Diag::stdoutDiag() {
    static StdoutDiag d;
    return d;
}

} // namespace m11
