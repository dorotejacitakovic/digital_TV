package m11.core.platform;

/**
 * PAL ugovor za vreme (MW-13, API 9.5): UTC za EPG, monotono vreme za rokove i nadzor prijema.
 * Medijska pozicija je zasebna i određuje se iz PCR-a (TR-027).
 */
public interface Clock {
    long nowUtcMs();

    long monotonicMs();

    Clock SYSTEM = new Clock() {
        @Override
        public long nowUtcMs() {
            return System.currentTimeMillis();
        }

        @Override
        public long monotonicMs() {
            return System.nanoTime() / 1_000_000L;
        }
    };
}
