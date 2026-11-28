package m11.core.platform;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** PAL ugovor za tajmere i izvršavanje (MW-13, API 9.5: schedule / cancel / dispatch). */
public interface Scheduler {
    interface Cancellable {
        void cancel();
    }

    Cancellable schedule(Runnable task, long delayMs);

    Cancellable scheduleRepeating(Runnable task, long periodMs);

    /** Podrazumevana implementacija nad jednim pozadinskim izvršiocem (radi i na Androidu i na JVM-u). */
    final class Executor implements Scheduler {
        private final ScheduledExecutorService ex;

        public Executor(String name) {
            ex = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, name);
                t.setDaemon(true);
                return t;
            });
        }

        @Override
        public Cancellable schedule(Runnable task, long delayMs) {
            ScheduledFuture<?> f = ex.schedule(task, delayMs, TimeUnit.MILLISECONDS);
            return () -> f.cancel(false);
        }

        @Override
        public Cancellable scheduleRepeating(Runnable task, long periodMs) {
            ScheduledFuture<?> f = ex.scheduleAtFixedRate(task, periodMs, periodMs, TimeUnit.MILLISECONDS);
            return () -> f.cancel(false);
        }

        public void shutdown() {
            ex.shutdownNow();
        }
    }
}
