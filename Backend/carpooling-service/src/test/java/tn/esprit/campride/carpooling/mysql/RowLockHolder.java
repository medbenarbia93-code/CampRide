package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import tn.esprit.campride.carpooling.repository.TrajetRepository;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Holds the trip row lock (the locking read the services use) in an uncommitted transaction until closed. */
final class RowLockHolder implements AutoCloseable {

    private final CountDownLatch release = new CountDownLatch(1);
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Future<?> done;

    RowLockHolder(ConcurrencyEnv e, UUID trajetId) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        TransactionTemplate tx = new TransactionTemplate(e.bean(PlatformTransactionManager.class));
        TrajetRepository repo = e.bean(TrajetRepository.class);
        done = pool.submit(() -> tx.execute(status -> {
            repo.findByIdForUpdate(trajetId).orElseThrow();
            locked.countDown();
            try {
                release.await(90, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return null;
        }));
        assertThat(locked.await(30, TimeUnit.SECONDS)).as("holder owns the row lock").isTrue();
    }

    @Override
    public void close() throws Exception {
        release.countDown();
        try {
            done.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }
    }
}
