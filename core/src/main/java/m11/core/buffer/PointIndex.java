package m11.core.buffer;

import java.util.Arrays;

/** Kružni indeks tačaka (logički pomeraj, vreme u 90 kHz, PTS), rastući po pomeraju; brisanje sa početka. */
final class PointIndex {
    private long[] off = new long[1024];
    private long[] time = new long[1024];
    private long[] pts = new long[1024];
    private int head = 0;
    private int size = 0;

    int size() {
        return size;
    }

    void clear() {
        head = 0;
        size = 0;
    }

    void add(long offset, long time90k, long pts90k) {
        if (size == off.length) grow();
        int i = (head + size) % off.length;
        off[i] = offset;
        time[i] = time90k;
        pts[i] = pts90k;
        size++;
    }

    private void grow() {
        int n = off.length * 2;
        long[] o2 = new long[n], t2 = new long[n], p2 = new long[n];
        for (int k = 0; k < size; k++) {
            int i = (head + k) % off.length;
            o2[k] = off[i];
            t2[k] = time[i];
            p2[k] = pts[i];
        }
        off = o2;
        time = t2;
        pts = p2;
        head = 0;
    }

    void removeBefore(long offset) {
        while (size > 0 && off[head] < offset) {
            head = (head + 1) % off.length;
            size--;
        }
    }

    long offset(int k) {
        return off[(head + k) % off.length];
    }

    long time(int k) {
        return time[(head + k) % off.length];
    }

    long pts(int k) {
        return pts[(head + k) % off.length];
    }

    /** Indeks poslednje tačke sa pomerajem ≤ offset, ili -1. */
    int floor(long offset) {
        int lo = 0, hi = size - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (offset(mid) <= offset) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

    /** Indeks poslednje tačke sa vremenom ≤ t90k (vreme je neopadajuće), ili -1. */
    int floorTime(long t90k) {
        int lo = 0, hi = size - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (time(mid) <= t90k) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

    @Override
    public String toString() {
        return "PointIndex" + Arrays.toString(Arrays.copyOf(off, Math.min(size, 4)));
    }
}
