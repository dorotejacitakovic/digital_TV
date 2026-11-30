// Nit middleware-a (event loop) i pozadinske niti za blokirajuće pozive (RTSP, HTTP).
// C++ ekvivalent m11.core.platform.Scheduler.Executor i Java io izvršioca. Sve kontrolne odluke izvršavaju se u
// jednoj niti, pa je redosled događaja deterministički. Niti se pri gašenju zaustavljaju i čekaju (NFR-N04);
// nit petlje može da se prikači na JVM kroz onStart/onStop (JNI).
#pragma once

#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <future>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

namespace m11 {

class EventLoop {
public:
    using Task = std::function<void()>;

    explicit EventLoop(std::string name, Task onStart = {}, Task onStop = {});
    ~EventLoop();
    EventLoop(const EventLoop &) = delete;
    EventLoop &operator=(const EventLoop &) = delete;

    /** Zadatak posle delayMs; vraća identifikator za cancel. Izuzetak u zadatku se beleži i ne prekida petlju. */
    uint64_t schedule(Task task, int64_t delayMs);
    uint64_t scheduleRepeating(Task task, int64_t periodMs);
    void cancel(uint64_t id);
    void post(Task task) { schedule(std::move(task), 0); }
    bool inLoop() const { return std::this_thread::get_id() == threadId_; }
    bool running() const;

    /** Izvršava f u niti petlje i vraća rezultat (direktno ako je već u njoj). @throws ako je petlja zaustavljena */
    template <class F>
    auto call(F f) -> decltype(f()) {
        using R = decltype(f());
        if (inLoop()) return f();
        auto task = std::make_shared<std::packaged_task<R()>>(std::move(f));
        std::future<R> result = task->get_future();
        {
            std::lock_guard<std::mutex> g(mutex_);
            if (stopping_) throw std::runtime_error("petlja middleware-a je zaustavljena");
        }
        post([task] { (*task)(); });
        return result.get();
    }

    /** Zaustavlja petlju (zadaci na čekanju se odbacuju) i čeka nit. */
    void shutdown();

private:
    struct Entry {
        uint64_t id;
        int64_t periodMs;
        Task task;
    };
    void run();

    const std::string name_;
    Task onStart_, onStop_;
    mutable std::mutex mutex_;
    std::condition_variable cv_;
    std::multimap<std::chrono::steady_clock::time_point, Entry> queue_;
    std::set<uint64_t> cancelled_;
    uint64_t nextId_ = 1;
    bool stopping_ = false;
    std::thread thread_;
    std::thread::id threadId_;
};

/** Pozadinske niti za blokirajuće pozive; pri gašenju se izvrše preostali zadaci i niti se čekaju. */
class IoExecutor {
public:
    explicit IoExecutor(int threads);
    ~IoExecutor();
    IoExecutor(const IoExecutor &) = delete;
    IoExecutor &operator=(const IoExecutor &) = delete;

    void execute(std::function<void()> task);
    void shutdown();

private:
    void work();

    std::mutex mutex_;
    std::condition_variable cv_;
    std::deque<std::function<void()>> tasks_;
    bool stopping_ = false;
    std::vector<std::thread> threads_;
};

} // namespace m11
