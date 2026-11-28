package m11.core.platform;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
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
        private volatile Thread thread;

        public Executor(String name) {
            ex = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, name);
                t.setDaemon(true);
                thread = t;
                return t;
            });
        }

        /** Da li se poziv izvršava u niti ovog izvršioca (event loop middleware-a). */
        public boolean inLoop() {
            return Thread.currentThread() == thread;
        }

        /** Izvršava zadatak u niti izvršioca i vraća rezultat (direktno ako je već u njoj). */
        public <T> T call(Callable<T> task) {
            try {
                if (inLoop()) return task.call();
                return ex.submit(task).get();
            } catch (ExecutionException e) {
                Throwable c = e.getCause();
                if (c instanceof RuntimeException) throw (RuntimeException) c;
                throw new IllegalStateException(c);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        /** Izuzetak u zadatku se beleži i ne prekida event loop (ni ponavljani zadatak). */
        private static Runnable guarded(Runnable task) {
            return () -> {
                try {
                    task.run();
                } catch (Throwable t) {
                    System.err.println("E/M11-LOOP: neuhvaćen izuzetak u zadatku: " + t);
                    t.printStackTrace();
                }
            };
        }

        @Override
        public Cancellable schedule(Runnable task, long delayMs) {
            ScheduledFuture<?> f = ex.schedule(guarded(task), delayMs, TimeUnit.MILLISECONDS);
            return () -> f.cancel(false);
        }

        @Override
        public Cancellable scheduleRepeating(Runnable task, long periodMs) {
            ScheduledFuture<?> f = ex.scheduleAtFixedRate(guarded(task), periodMs, periodMs, TimeUnit.MILLISECONDS);
            return () -> f.cancel(false);
        }

        public void shutdown() {
            ex.shutdownNow();
        }
    }
}
