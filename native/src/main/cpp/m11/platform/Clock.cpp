#include "Clock.h"

#include <chrono>

namespace m11 {

namespace {
class SystemClock final : public Clock {
public:
    int64_t nowUtcMs() const override {
        using namespace std::chrono;
        return duration_cast<milliseconds>(system_clock::now().time_since_epoch()).count();
    }

    int64_t monotonicMs() const override {
        using namespace std::chrono;
        return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
    }
};
} // namespace

const Clock &Clock::system() {
    static SystemClock c;
    return c;
}

} // namespace m11
