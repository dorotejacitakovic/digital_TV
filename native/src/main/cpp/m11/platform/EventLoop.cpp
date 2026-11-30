#include "EventLoop.h"

#include <cstdio>
#include <exception>

namespace m11 {

namespace {
void guarded(const std::function<void()> &task, const std::string &where) {
    try {
        task();
    } catch (const std::exception &e) {
        std::fprintf(stderr, "E/M11-LOOP: neuhvaćen izuzetak u %s: %s\n", where.c_str(), e.what());
    } catch (...) {
        std::fprintf(stderr, "E/M11-LOOP: neuhvaćen izuzetak u %s\n", where.c_str());
    }
}
} // namespace

EventLoop::EventLoop(std::string name, Task onStart, Task onStop)
        : name_(std::move(name)), onStart_(std::move(onStart)), onStop_(std::move(onStop)) {
    std::promise<std::thread::id> started;
    auto id = started.get_future();
    thread_ = std::thread([this, &started] {
        started.set_value(std::this_thread::get_id());
        run();
    });
    threadId_ = id.get();
}

EventLoop::~EventLoop() { shutdown(); }

bool EventLoop::running() const {
    std::lock_guard<std::mutex> g(mutex_);
    return !stopping_;
}

uint64_t EventLoop::schedule(Task task, int64_t delayMs) {
    std::lock_guard<std::mutex> g(mutex_);
    if (stopping_) return 0;
    uint64_t id = nextId_++;
    queue_.emplace(std::chrono::steady_clock::now() + std::chrono::milliseconds(delayMs), Entry{id, 0, std::move(task)});
    cv_.notify_all();
    return id;
}

uint64_t EventLoop::scheduleRepeating(Task task, int64_t periodMs) {
    std::lock_guard<std::mutex> g(mutex_);
    if (stopping_) return 0;
    uint64_t id = nextId_++;
    queue_.emplace(std::chrono::steady_clock::now() + std::chrono::milliseconds(periodMs),
                   Entry{id, periodMs, std::move(task)});
    cv_.notify_all();
    return id;
}

void EventLoop::cancel(uint64_t id) {
    if (id == 0) return;
    std::lock_guard<std::mutex> g(mutex_);
    cancelled_.insert(id);
}

void EventLoop::run() {
    if (onStart_) guarded(onStart_, name_ + " (start)");
    std::unique_lock<std::mutex> lock(mutex_);
    while (!stopping_) {
        if (queue_.empty()) {
            cv_.wait(lock);
            continue;
        }
        auto it = queue_.begin();
        if (it->first > std::chrono::steady_clock::now()) {
            cv_.wait_until(lock, it->first);
            continue;
        }
        Entry e = std::move(it->second);
        auto when = it->first;
        queue_.erase(it);
        if (cancelled_.erase(e.id) > 0) continue;
        if (e.periodMs > 0) queue_.emplace(when + std::chrono::milliseconds(e.periodMs), Entry{e.id, e.periodMs, e.task});
        lock.unlock();
        guarded(e.task, name_);
        lock.lock();
    }
    queue_.clear();
    lock.unlock();
    if (onStop_) guarded(onStop_, name_ + " (stop)");
}

void EventLoop::shutdown() {
    {
        std::lock_guard<std::mutex> g(mutex_);
        stopping_ = true;
        cv_.notify_all();
    }
    if (thread_.joinable()) {
        if (inLoop()) {
            thread_.detach(); // gašenje iz same petlje: nit završava posle tekućeg zadatka
        } else {
            thread_.join();
        }
    }
}

IoExecutor::IoExecutor(int threads) {
    for (int i = 0; i < threads; i++) threads_.emplace_back(&IoExecutor::work, this);
}

IoExecutor::~IoExecutor() { shutdown(); }

void IoExecutor::execute(std::function<void()> task) {
    std::unique_lock<std::mutex> lock(mutex_);
    if (stopping_) {
        // posle gašenja se zadatak izvršava odmah u pozivajućoj niti (npr. zatvaranje rute)
        lock.unlock();
        guarded(task, "io");
        return;
    }
    tasks_.push_back(std::move(task));
    cv_.notify_one();
}

void IoExecutor::work() {
    while (true) {
        std::function<void()> task;
        {
            std::unique_lock<std::mutex> lock(mutex_);
            cv_.wait(lock, [this] { return stopping_ || !tasks_.empty(); });
            if (tasks_.empty()) return; // stopping_ i nema više zadataka
            task = std::move(tasks_.front());
            tasks_.pop_front();
        }
        guarded(task, "io");
    }
}

void IoExecutor::shutdown() {
    {
        std::lock_guard<std::mutex> g(mutex_);
        if (stopping_ && threads_.empty()) return;
        stopping_ = true;
        cv_.notify_all();
    }
    for (auto &t : threads_) {
        if (t.joinable()) t.join();
    }
    threads_.clear();
}

} // namespace m11
