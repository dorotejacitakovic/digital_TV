// Indeks tačaka (logički pomeraj, vreme u 90 kHz, PTS), rastući po pomeraju; brisanje sa početka.
// C++ port m11.core.buffer.PointIndex.
#pragma once

#include <cstdint>
#include <deque>

namespace m11 {

class PointIndex {
public:
    int size() const { return int(points_.size()); }

    void clear() { points_.clear(); }

    void add(int64_t offset, int64_t time90k, int64_t pts90k) { points_.push_back({offset, time90k, pts90k}); }

    void removeBefore(int64_t offset) {
        while (!points_.empty() && points_.front().offset < offset) points_.pop_front();
    }

    int64_t offset(int k) const { return points_[size_t(k)].offset; }
    int64_t time(int k) const { return points_[size_t(k)].time; }
    int64_t pts(int k) const { return points_[size_t(k)].pts; }

    /** Indeks poslednje tačke sa pomerajem ≤ offset, ili -1. */
    int floor(int64_t off) const {
        int lo = 0, hi = size() - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) / 2;
            if (offset(mid) <= off) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

    /** Indeks poslednje tačke sa vremenom ≤ t90k (vreme je neopadajuće), ili -1. */
    int floorTime(int64_t t90k) const {
        int lo = 0, hi = size() - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) / 2;
            if (time(mid) <= t90k) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

private:
    struct Point {
        int64_t offset;
        int64_t time;
        int64_t pts;
    };
    std::deque<Point> points_;
};

} // namespace m11
