package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import tn.esprit.campride.carpooling.dto.BlocageRequestDTO;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * One real application (production wiring, Flyway-managed schema) on its own MySQL database, plus the helpers the
 * concurrency ITs share. Fixtures are committed through the real repositories; the final state is always read through
 * a separate JDBC connection (a fresh, auto-committed transaction), never through the code under test.
 */
final class ConcurrencyEnv implements AutoCloseable {

    static final int POOL = 24;
    static final List<String> REPORT = new ArrayList<>();

    final String database = MigrationSupport.newDatabase();
    final ConfigurableApplicationContext ctx;
    final JdbcTemplate verify = MigrationSupport.jdbc(database);
    private final long deadlocksBefore;
    private final long timeoutsBefore;

    ConcurrencyEnv(String... extraArgs) {
        List<String> args = new ArrayList<>(List.of("--spring.datasource.hikari.maximum-pool-size=" + POOL));
        args.addAll(List.of(extraArgs));
        ctx = StartupSupport.start(database, args.toArray(new String[0]));
        deadlocksBefore = metric("lock_deadlocks");
        timeoutsBefore = metric("lock_timeouts");
    }

    <T> T bean(Class<T> type) {
        return ctx.getBean(type);
    }

    long metric(String name) {
        Long v = verify.queryForObject("select count from information_schema.innodb_metrics where name = ?",
                Long.class, name);
        return v == null ? 0 : v;
    }

    long deadlocks() {
        return metric("lock_deadlocks") - deadlocksBefore;
    }

    long lockTimeouts() {
        return metric("lock_timeouts") - timeoutsBefore;
    }

    // ---------------------------------------------------------------- fixtures (committed)

    Trajet trajet(int seats) {
        Vehicule v = new Vehicule();
        v.setProprietaireId(UUID.randomUUID());
        v.setMarque("Renault");
        v.setModele("Clio");
        v.setPlaque("123 TUN 4567");
        v.setPlaces(4);
        v = bean(VehiculeRepository.class).save(v);
        Trajet t = new Trajet();
        t.setConducteurId(v.getProprietaireId());
        t.setVehicule(v);
        t.setDepart("Tunis");
        t.setDestination("Tabarka");
        t.setDateDepart(LocalDateTime.now().plusDays(2));
        t.setPrixParPlace(new BigDecimal("10.00"));
        t.setPlacesTotales(seats);
        t.setPlacesDisponibles(seats);
        t.setStatut(StatutTrajet.PUBLIE);
        return bean(TrajetRepository.class).save(t);
    }

    static BlocageRequestDTO req(UUID reservation, int places) {
        BlocageRequestDTO d = new BlocageRequestDTO();
        d.setReservationId(reservation);
        d.setNombrePlaces(places);
        return d;
    }

    // ---------------------------------------------------------------- final state, fresh transaction

    int seats(UUID trajetId) {
        return verify.queryForObject("select places_disponibles from trajet where id = ?", Integer.class,
                trajetId.toString());
    }

    String statut(UUID trajetId) {
        return verify.queryForObject("select statut from trajet where id = ?", String.class, trajetId.toString());
    }

    int holds(UUID trajetId) {
        return verify.queryForObject("select count(*) from blocage_places where trajet_id = ?", Integer.class,
                trajetId.toString());
    }

    int heldSeats(UUID trajetId) {
        return verify.queryForObject("select coalesce(sum(nombre_places), 0) from blocage_places "
                + "where trajet_id = ? and statut = 'ACTIF'", Integer.class, trajetId.toString());
    }

    int holdsForReservation(UUID reservationId) {
        return verify.queryForObject("select count(*) from blocage_places where reservation_id = ?", Integer.class,
                reservationId.toString());
    }

    /** InnoDB transactions currently waiting for a row lock (observed, so no sleep is needed to know a worker blocks). */
    int lockWaiters() {
        return verify.queryForObject("select count(*) from information_schema.innodb_trx where trx_state = 'LOCK WAIT'",
                Integer.class);
    }

    String holdStatut(UUID reservationId) {
        return verify.queryForObject("select statut from blocage_places where reservation_id = ?", String.class,
                reservationId.toString());
    }

    /** Seats of ACTIF and CONFIRME holds: what the trip's availability must account for. */
    int committedSeats(UUID trajetId) {
        return verify.queryForObject("select coalesce(sum(nombre_places), 0) from blocage_places "
                + "where trajet_id = ? and statut in ('ACTIF', 'CONFIRME')", Integer.class, trajetId.toString());
    }

    int ledger(UUID eventId) {
        return verify.queryForObject("select count(*) from evenement_traite where event_id = ?", Integer.class,
                eventId.toString());
    }

    int ledgerForReservation(UUID reservationId) {
        return verify.queryForObject("select count(*) from evenement_traite where reservation_id = ?", Integer.class,
                reservationId.toString());
    }

    /** Waits (bounded, polling InnoDB's own wait list) until n transactions are blocked on a row lock. */
    boolean awaitLockWaiters(int n, int seconds) {
        // MySQL refreshes innodb_trx only if it was not read for 0.1 s: polling faster can stay stale until timeout
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (lockWaiters() >= n) {
                return true;
            }
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(150));
        }
        return lockWaiters() >= n;
    }

    // ---------------------------------------------------------------- racing

    /** Runs the tasks on separate threads (one pooled connection each), released together; returns result or Throwable. */
    static List<Object> race(List<Callable<Object>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!go.await(60, TimeUnit.SECONDS)) {
                        return new IllegalStateException("start barrier not released");
                    }
                    try {
                        return task.call();
                    } catch (Throwable t) {
                        return t;
                    }
                }));
            }
            assertThat(ready.await(60, TimeUnit.SECONDS)).as("all workers ready").isTrue();
            go.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> f : futures) {
                outcomes.add(f.get(120, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }
    }

    static long successes(List<Object> outcomes) {
        return outcomes.stream().filter(o -> !(o instanceof Throwable)).count();
    }

    static List<Throwable> failures(List<Object> outcomes) {
        return outcomes.stream().filter(o -> o instanceof Throwable).map(o -> (Throwable) o).toList();
    }

    /** True for a deadlock / lock wait timeout anywhere in the cause chain. */
    static boolean isLockFailure(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            String m = String.valueOf(c.getMessage()).toLowerCase();
            if (m.contains("deadlock") || m.contains("lock wait timeout")) {
                return true;
            }
        }
        return false;
    }

    static void record(String scenario, String rounds, String outcome) {
        synchronized (REPORT) {
            REPORT.add(String.format("%-52s | %-8s | %s", scenario, rounds, outcome));
        }
    }

    @Override
    public void close() {
        try {
            record("[database] InnoDB deadlocks / lock timeouts during the class", "-",
                    deadlocks() + " / " + lockTimeouts());
        } finally {
            ctx.close();
            MigrationSupport.drop(database);
        }
    }

    static void writeReport(String name) {
        try {
            Path file = Path.of("target", name);
            Files.createDirectories(file.getParent());
            synchronized (REPORT) {
                Files.write(file, REPORT, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
