package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Diagnostic: how long does a seat request wait for a trip row locked by another transaction on real MySQL, and is the
 * repository's 5 s "jakarta.persistence.lock.timeout" hint honoured? The database timeout settings are NOT changed:
 * the observed behaviour is whatever the session's innodb_lock_wait_timeout gives. Every wait is bounded.
 */
class MySqlSeatLockTimeoutIT {

    private static final long HINT_MS = 5_000;
    private static final long PROBE_SECONDS = 12;   // well above the 5 s hint
    private static final long SAFETY_SECONDS = 100; // bound for the whole observation

    private static ConcurrencyEnv env;

    @BeforeAll
    static void start() {
        env = new ConcurrencyEnv();
    }

    @AfterAll
    static void stop() {
        try {
            ConcurrencyEnv.writeReport("mysql-lock-timeout-report.txt");
        } finally {
            env.close();
        }
    }

    @Test
    void blockedSeatRequest_waitsForTheRowLock_andTheObservedTimeoutIsRecorded() throws Exception {
        Trajet t = env.trajet(2);
        UUID trajetId = t.getId();
        JdbcTemplate app = new JdbcTemplate(env.bean(javax.sql.DataSource.class));
        long sessionTimeout = app.queryForObject("select @@session.innodb_lock_wait_timeout", Long.class);
        long globalTimeout = app.queryForObject("select @@global.innodb_lock_wait_timeout", Long.class);

        TransactionTemplate tx = new TransactionTemplate(env.bean(PlatformTransactionManager.class));
        TrajetRepository repo = env.bean(TrajetRepository.class);
        IBlocagePlacesService service = env.bean(IBlocagePlacesService.class);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        long timeoutsBefore = env.lockTimeouts();
        try {
            // connection 1: holds the trip row lock (same locking read the service uses), uncommitted
            Future<?> holder = pool.submit(() -> tx.execute(status -> {
                repo.findByIdForUpdate(trajetId).orElseThrow();
                locked.countDown();
                try {
                    release.await(SAFETY_SECONDS + 20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }));
            assertThat(locked.await(30, TimeUnit.SECONDS)).as("holder owns the row lock").isTrue();

            // connection 2: the real service call, which must queue behind the lock
            long start = System.nanoTime();
            Future<Object> worker = pool.submit(() -> {
                try {
                    return service.bloquerPlaces(trajetId, ConcurrencyEnv.req(UUID.randomUUID(), 1));
                } catch (Throwable e) {
                    return e;
                }
            });

            boolean finishedWithinProbe = true;
            int waitersAtProbe = -1;
            Object outcome;
            try {
                outcome = worker.get(PROBE_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException stillBlocked) {
                finishedWithinProbe = false;
                waitersAtProbe = env.lockWaiters();
                outcome = worker.get(SAFETY_SECONDS - PROBE_SECONDS, TimeUnit.SECONDS);
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            release.countDown();
            holder.get(30, TimeUnit.SECONDS);

            // the request never got the lock while it was held: it ended with a lock failure, not a hold
            assertThat(outcome).isInstanceOf(Throwable.class);
            Throwable failure = (Throwable) outcome;
            assertThat(ConcurrencyEnv.isLockFailure(failure)).as(failure.toString()).isTrue();
            assertThat(elapsedMs).isGreaterThanOrEqualTo(HINT_MS - 500);
            assertThat(env.seats(trajetId)).isEqualTo(2);
            assertThat(env.holds(trajetId)).isZero();
            // not wedged: with the lock released the same request works
            assertThat(service.bloquerPlaces(trajetId, ConcurrencyEnv.req(UUID.randomUUID(), 1)).cree()).isTrue();

            boolean hintHonoured = elapsedMs < HINT_MS + 3_000;
            StringBuilder causes = new StringBuilder();
            for (Throwable c = failure; c != null; c = c.getCause()) {
                causes.append(c.getClass().getSimpleName()).append(" > ");
            }
            ConcurrencyEnv.record("8. row-lock wait, session innodb_lock_wait_timeout", "1x",
                    sessionTimeout + " s (global " + globalTimeout + " s)");
            ConcurrencyEnv.record("8. jakarta.persistence.lock.timeout hint = " + HINT_MS + " ms", "1x",
                    (hintHonoured ? "HONOURED" : "NOT HONOURED") + ": request failed after " + elapsedMs + " ms"
                            + (finishedWithinProbe ? "" : "; still blocked after " + PROBE_SECONDS + " s with "
                            + waitersAtProbe + " transaction(s) in LOCK WAIT"));
            ConcurrencyEnv.record("8. exception surfaced to the caller", "1x", causes.toString().replaceAll(" > $", ""));
            ConcurrencyEnv.record("8. InnoDB lock_timeouts counter delta", "1x",
                    String.valueOf(env.lockTimeouts() - timeoutsBefore));
        } finally {
            release.countDown();
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }
    }
}
