package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.exception.EvenementReservationRejeteException;
import tn.esprit.campride.carpooling.exception.PlacesInsuffisantesException;
import tn.esprit.campride.carpooling.messaging.ReservationCancelledEvent;
import tn.esprit.campride.carpooling.messaging.ReservationConfirmedEvent;
import tn.esprit.campride.carpooling.mysql.StartupSupport.FaultInjection;
import tn.esprit.campride.carpooling.mysql.StartupSupport.TestClock;
import tn.esprit.campride.carpooling.service.BlocageExpirationScheduler;
import tn.esprit.campride.carpooling.service.BlocageExpirationScheduler.Bilan;
import tn.esprit.campride.carpooling.service.BlocageExpirationService;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService;
import tn.esprit.campride.carpooling.service.ITrajetService;
import tn.esprit.campride.carpooling.service.ReservationEventService;
import tn.esprit.campride.carpooling.service.ReservationEventService.Resultat;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reservation lifecycle (hold expiration, reservation events, trip cancellation) against real MySQL 8.4 / InnoDB with
 * the production application (Flyway schema, real services, repositories and transactions). Time is controlled through
 * the application's Clock; events are applied by direct service calls (RabbitMQ is Phase 9B). Every worker has its
 * own connection and transaction, fixtures are committed and the final state is read over a separate connection.
 */
class MySqlReservationLifecycleConcurrencyIT {

    private static ConcurrencyEnv env;
    private static IBlocagePlacesService blocages;
    private static ITrajetService trajets;
    private static ReservationEventService events;
    private static BlocageExpirationService expiration;
    private static BlocageExpirationScheduler scheduler;
    private static TransactionTemplate tx;

    @BeforeAll
    static void start() {
        env = new ConcurrencyEnv();
        blocages = env.bean(IBlocagePlacesService.class);
        trajets = env.bean(ITrajetService.class);
        events = env.bean(ReservationEventService.class);
        expiration = env.bean(BlocageExpirationService.class);
        scheduler = new BlocageExpirationScheduler(expiration, 50); // the @Scheduled bean is off in tests
        tx = new TransactionTemplate(env.bean(PlatformTransactionManager.class));
    }

    @AfterAll
    static void stop() {
        try {
            assertThat(env.deadlocks()).as("InnoDB deadlocks").isZero();
            assertThat(env.lockTimeouts()).as("InnoDB lock wait timeouts: only the locked-trip scheduler test")
                    .isEqualTo(1);
        } finally {
            env.close();
            ConcurrencyEnv.writeReport("mysql-lifecycle-report.txt");
        }
    }

    @BeforeEach
    void clean() {
        TestClock.reset();
        FaultInjection.disarm();
        env.verify.update("delete from blocage_places"); // earlier tests' leftovers must not be due in this one
    }

    @AfterEach
    void restore() {
        TestClock.reset();
        FaultInjection.disarm();
    }

    // ------------------------------------------------------------------ helpers

    /** Whole second + 123456 microseconds, so sub-second boundaries are exercised. */
    private static Instant base() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).plusNanos(123_456_000);
    }

    private UUID hold(Trajet t, int places, Instant at) {
        TestClock.set(at);
        UUID reservation = UUID.randomUUID();
        blocages.bloquerPlaces(t.getId(), ConcurrencyEnv.req(reservation, places));
        return reservation;
    }

    private static ReservationConfirmedEvent confirmed(UUID reservation, Trajet t, UUID eventId) {
        return new ReservationConfirmedEvent(eventId, Instant.now(), reservation, t.getId());
    }

    private static ReservationCancelledEvent cancelled(UUID reservation, Trajet t, int places, UUID eventId) {
        return new ReservationCancelledEvent(eventId, Instant.now(), reservation, t.getId(), places, "test");
    }

    private static Callable<Object> confirm(UUID reservation, Trajet t, UUID eventId) {
        return () -> events.confirmer(confirmed(reservation, t, eventId));
    }

    private static Callable<Object> cancel(UUID reservation, Trajet t, int places, UUID eventId) {
        return () -> events.annuler(cancelled(reservation, t, places, eventId));
    }

    private static Callable<Object> expire(Trajet t) {
        return () -> expiration.expirerPourTrajet(t.getId());
    }

    /** Seats must equal capacity minus the ACTIF/CONFIRME holds; a live trip is COMPLET exactly when it has no seat. */
    private void assertConsistent(Trajet t, int capacity) {
        int seats = env.seats(t.getId());
        assertThat(seats).as("seats = capacity - committed holds").isEqualTo(capacity - env.committedSeats(t.getId()));
        assertThat(seats).isBetween(0, capacity);
        String statut = env.statut(t.getId());
        if (!statut.equals("ANNULE") && !statut.equals("TERMINE")) {
            assertThat(statut).isEqualTo(seats == 0 ? "COMPLET" : "PUBLIE");
        }
    }

    private static void assertOnly(List<Object> outcomes, Class<?>... allowed) {
        for (Throwable t : ConcurrencyEnv.failures(outcomes)) {
            assertThat(ConcurrencyEnv.isLockFailure(t)).as("deadlock / lock timeout: " + t).isFalse();
            assertThat(t).as("unexpected exception").isInstanceOfAny(allowed);
        }
    }

    /** Two-task race whose submission order alternates, so neither task is systematically the first to start. */
    private static List<Object> raceAlternating(int round, Callable<Object> a, Callable<Object> b) throws Exception {
        if (round % 2 == 0) {
            return ConcurrencyEnv.race(List.of(a, b));
        }
        List<Object> swapped = ConcurrencyEnv.race(List.of(b, a));
        return List.of(swapped.get(1), swapped.get(0));
    }

    /**
     * Forces the order: {@code first} runs inside an open transaction (its locks are held, nothing committed), then
     * {@code second} is started on another connection and observed blocked on the trip row lock; only then does
     * {@code first} commit. Returns {first result, second result}.
     */
    private static Object[] forcedOrder(Callable<Object> first, Callable<Object> second) throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Object[] firstResult = new Object[1];
            Future<Object> later = tx.execute(status -> {
                try {
                    firstResult[0] = first.call();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                Future<Object> f = pool.submit(() -> {
                    try {
                        return second.call();
                    } catch (Throwable e) {
                        return e;
                    }
                });
                assertThat(env.awaitLockWaiters(1, 10)).as("second task queued behind the first").isTrue();
                return f;
            });
            return new Object[] {firstResult[0], later.get(30, TimeUnit.SECONDS)};
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }
    }

    private static void tally(Map<String, Integer> total, List<Object> outcomes) {
        for (Object o : outcomes) {
            String key = o instanceof Throwable t ? t.getClass().getSimpleName()
                    : o instanceof IBlocagePlacesService.Resultat ? "bloque" : String.valueOf(o);
            total.merge(key, 1, Integer::sum);
        }
    }

    private static long count(List<Object> outcomes, Object value) {
        return outcomes.stream().filter(value::equals).count();
    }

    private static int sumInts(List<Object> outcomes) {
        return outcomes.stream().filter(o -> o instanceof Integer).mapToInt(o -> (Integer) o).sum();
    }

    // ------------------------------------------------------------------ 1. concurrent expiration workers

    @Test
    void concurrentExpirationWorkers_restoreSeatsExactlyOnce() throws Exception {
        int rounds = 15;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            Trajet t = env.trajet(5);
            UUID a = hold(t, 2, base);
            UUID b = hold(t, 1, base);
            UUID c = hold(t, 1, base.plus(10, ChronoUnit.MINUTES)); // stays active: a double restoration would show
            TestClock.set(base.plus(16, ChronoUnit.MINUTES));

            List<Callable<Object>> tasks = new ArrayList<>();
            for (int k = 0; k < 4; k++) {
                tasks.add(expire(t));
            }
            for (int k = 0; k < 2; k++) {
                tasks.add(() -> scheduler.executer().blocages());
            }
            List<Object> outcomes = ConcurrencyEnv.race(tasks);

            assertOnly(outcomes);
            assertThat(sumInts(outcomes)).as("holds expired, summed over all workers").isEqualTo(2);
            assertThat(env.seats(t.getId())).isEqualTo(4);
            assertThat(env.holdStatut(a)).isEqualTo("EXPIRE");
            assertThat(env.holdStatut(b)).isEqualTo("EXPIRE");
            assertThat(env.holdStatut(c)).isEqualTo("ACTIF");
            assertConsistent(t, 5);
            tally(total, outcomes);
        }
        ConcurrencyEnv.record("1. 4 expiration workers + 2 scheduler passes", rounds + "x",
                "holds expired exactly once (2 per round), seats restored once; outcomes " + total);
    }

    // ------------------------------------------------------------------ 2. expiration racing new blocking

    @Test
    void expirationRacingNewSeatBlocking_neverOverbooks() throws Exception {
        int rounds = 20;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            // shape 1: full trip of 2, one expired hold of 2, two requests for 2
            Trajet one = env.trajet(2);
            UUID x = hold(one, 2, base);
            // shape 2: full trip of 4, two expired holds of 2, two requests for 3
            Trajet two = env.trajet(4);
            UUID y1 = hold(two, 2, base);
            UUID y2 = hold(two, 2, base);
            TestClock.set(base.plus(16, ChronoUnit.MINUTES));

            List<Object> first = ConcurrencyEnv.race(List.of(expire(one),
                    () -> blocages.bloquerPlaces(one.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 2)),
                    () -> blocages.bloquerPlaces(one.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 2))));
            List<Object> second = ConcurrencyEnv.race(List.of(expire(two),
                    () -> blocages.bloquerPlaces(two.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 3)),
                    () -> blocages.bloquerPlaces(two.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 3))));

            assertOnly(first, PlacesInsuffisantesException.class);
            assertOnly(second, PlacesInsuffisantesException.class);
            assertThat(first.stream().skip(1).filter(o -> !(o instanceof Throwable)).count()).isEqualTo(1);
            assertThat(second.stream().skip(1).filter(o -> !(o instanceof Throwable)).count()).isEqualTo(1);
            assertThat(env.holdStatut(x)).isEqualTo("EXPIRE");
            assertThat(env.holdStatut(y1)).isEqualTo("EXPIRE");
            assertThat(env.holdStatut(y2)).isEqualTo("EXPIRE");
            assertThat(env.seats(one.getId())).isZero();
            assertThat(env.statut(one.getId())).isEqualTo("COMPLET");
            assertThat(env.seats(two.getId())).isEqualTo(1);
            assertThat(env.statut(two.getId())).isEqualTo("PUBLIE");
            assertConsistent(one, 2);
            assertConsistent(two, 4);
            tally(total, first);
            tally(total, second);
        }
        ConcurrencyEnv.record("2. expiration vs 2 new requests on a full trip", rounds + "x2",
                "exactly one request wins per trip, no overbooking; outcomes " + total);
    }

    // ------------------------------------------------------------------ 3. confirmation vs expiration, with the clock

    @Test
    void confirmationBeforeAtAndAfterExpiration_atMicrosecondPrecision() {
        Map<String, String> seen = new TreeMap<>();
        for (long offset : new long[] {-1, 0, 1}) {
            Instant base = base();
            Trajet t = env.trajet(2);
            UUID res = hold(t, 2, base);
            Instant expiry = base.plus(15, ChronoUnit.MINUTES);
            // Connector/J (serverTimezone=UTC) stores the instant as UTC wall time, whatever the JVM zone is
            String expected = LocalDateTime.ofInstant(expiry, ZoneOffset.UTC)
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS"));
            assertThat(env.verify.queryForObject("select date_format(expire_at, '%Y-%m-%d %H:%i:%s.%f') from "
                    + "blocage_places where reservation_id = ?", String.class, res.toString()))
                    .as("MySQL keeps the microseconds of expireAt (stored as UTC)").isEqualTo(expected);

            TestClock.set(expiry.plus(offset, ChronoUnit.MICROS));
            UUID eventId = UUID.randomUUID();
            Resultat result = events.confirmer(confirmed(res, t, eventId));

            if (offset < 0) {
                assertThat(result).isEqualTo(Resultat.CONFIRME);
                assertThat(env.holdStatut(res)).isEqualTo("CONFIRME");
                assertThat(env.seats(t.getId())).isZero();
                assertThat(env.ledger(eventId)).isEqualTo(1);
            } else {
                assertThat(result).isEqualTo(Resultat.REJETE_TARDIF);
                assertThat(env.holdStatut(res)).isEqualTo("EXPIRE");
                assertThat(env.seats(t.getId())).isEqualTo(2);
                assertThat(env.statut(t.getId())).isEqualTo("PUBLIE");
                assertThat(env.ledger(eventId)).as("a refused confirmation is recorded with its seat.rejected event").isEqualTo(1);
            }
            assertConsistent(t, 2);
            seen.put("expiry" + (offset > 0 ? "+" : "") + offset + "us", result.name());
        }
        ConcurrencyEnv.record("3a. confirmation at expiry -1us / 0 / +1us (sequential)", "3 cases",
                seen + " (isAfter is strict: exactly at expiry is already expired)");
    }

    @Test
    void confirmationRacingExpirationJustBeforeExpiry_alwaysConfirms() throws Exception {
        int rounds = 15;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            Trajet t = env.trajet(3);
            UUID res = hold(t, 2, base);
            hold(t, 1, base.plus(10, ChronoUnit.MINUTES));
            TestClock.set(base.plus(15, ChronoUnit.MINUTES).minus(1, ChronoUnit.MICROS));
            UUID eventId = UUID.randomUUID();

            List<Object> outcomes = ConcurrencyEnv.race(List.of(confirm(res, t, eventId), expire(t), expire(t)));

            assertOnly(outcomes);
            assertThat(outcomes.get(0)).isEqualTo(Resultat.CONFIRME);
            assertThat(outcomes.get(1)).isEqualTo(0);
            assertThat(outcomes.get(2)).isEqualTo(0);
            assertThat(env.holdStatut(res)).isEqualTo("CONFIRME");
            assertThat(env.seats(t.getId())).isZero();
            assertThat(env.ledger(eventId)).isEqualTo(1);
            assertConsistent(t, 3);
            tally(total, outcomes);
        }
        ConcurrencyEnv.record("3b. confirmation vs expiration at expiry -1us", rounds + "x",
                "always CONFIRME, expiration finds nothing due; " + total);
    }

    @Test
    void confirmationRacingExpirationAtAndAfterExpiry_neverConfirms_andRestoresOnce() throws Exception {
        int rounds = 20;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            Trajet t = env.trajet(3);
            UUID res = hold(t, 2, base);
            hold(t, 1, base.plus(10, ChronoUnit.MINUTES)); // active: double restoration would exceed 2 seats
            TestClock.set(base.plus(15, ChronoUnit.MINUTES).plus(i % 2, ChronoUnit.MICROS)); // exactly, then +1us
            UUID eventId = UUID.randomUUID();

            List<Object> outcomes = ConcurrencyEnv.race(List.of(confirm(res, t, eventId), expire(t), expire(t)));

            assertOnly(outcomes);
            assertThat(outcomes.get(0)).isEqualTo(Resultat.REJETE_TARDIF);
            assertThat(sumInts(outcomes)).as("hold expired by the workers (0 if the confirmation did it)")
                    .isBetween(0, 1);
            assertThat(env.holdStatut(res)).isEqualTo("EXPIRE");
            assertThat(env.seats(t.getId())).isEqualTo(2);
            assertThat(env.ledger(eventId)).isEqualTo(1);
            assertConsistent(t, 3);
            tally(total, outcomes);
        }
        ConcurrencyEnv.record("3c. confirmation vs expiration at expiry 0 / +1us", rounds + "x",
                "always REJETE_TARDIF, hold EXPIRE, seats restored once, refusal recorded; " + total);
    }

    // ------------------------------------------------------------------ 4. duplicate / repeated events

    @Test
    void identicalEventIdDeliveredConcurrently_isAppliedOnce() throws Exception {
        int rounds = 12;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            Trajet t = env.trajet(4);
            UUID confirmRes = hold(t, 2, base);
            UUID cancelRes = hold(t, 1, base);
            UUID confirmEvent = UUID.randomUUID();
            UUID cancelEvent = UUID.randomUUID();
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int k = 0; k < 6; k++) {
                tasks.add(confirm(confirmRes, t, confirmEvent));
                tasks.add(cancel(cancelRes, t, 1, cancelEvent));
            }

            List<Object> outcomes = ConcurrencyEnv.race(tasks);

            // a losing duplicate is a DOUBLON, or fails on the unique event_id after re-checking under the lock
            assertOnly(outcomes, DataIntegrityViolationException.class);
            List<Object> confirms = new ArrayList<>();
            List<Object> cancels = new ArrayList<>();
            for (int k = 0; k < outcomes.size(); k++) {
                (k % 2 == 0 ? confirms : cancels).add(outcomes.get(k));
            }
            assertThat(count(confirms, Resultat.CONFIRME)).isEqualTo(1);
            assertThat(count(cancels, Resultat.LIBERE)).isEqualTo(1);
            assertThat(env.ledger(confirmEvent)).isEqualTo(1);
            assertThat(env.ledger(cancelEvent)).isEqualTo(1);
            assertThat(env.holdStatut(confirmRes)).isEqualTo("CONFIRME");
            assertThat(env.holdStatut(cancelRes)).isEqualTo("LIBERE");
            assertThat(env.seats(t.getId())).isEqualTo(2); // 4 - 2 confirmed (the cancelled seat came back once)
            assertConsistent(t, 4);
            tally(total, outcomes);
        }
        ConcurrencyEnv.record("4a. same eventId x6, Confirmed and Cancelled", rounds + "x",
                "1 applied, 5 duplicates each, ledger 1 row per event; " + total);
    }

    @Test
    void distinctEventIdsForTheSameReservation_areIdempotentThroughTheHoldStateMachine() throws Exception {
        int rounds = 12;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            Trajet t = env.trajet(4);
            UUID confirmRes = hold(t, 2, base);
            UUID cancelRes = hold(t, 1, base);
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int k = 0; k < 6; k++) {
                tasks.add(confirm(confirmRes, t, UUID.randomUUID()));
                tasks.add(cancel(cancelRes, t, 1, UUID.randomUUID()));
            }

            List<Object> outcomes = ConcurrencyEnv.race(tasks);

            assertOnly(outcomes); // distinct ids never collide: no exception at all
            List<Object> confirms = new ArrayList<>();
            List<Object> cancels = new ArrayList<>();
            for (int k = 0; k < outcomes.size(); k++) {
                (k % 2 == 0 ? confirms : cancels).add(outcomes.get(k));
            }
            assertThat(count(confirms, Resultat.CONFIRME)).isEqualTo(1);
            assertThat(count(confirms, Resultat.DEJA_CONFIRME)).isEqualTo(5);
            assertThat(count(cancels, Resultat.LIBERE)).isEqualTo(1);
            assertThat(count(cancels, Resultat.IGNORE)).isEqualTo(5);
            assertThat(env.ledgerForReservation(confirmRes)).isEqualTo(6);
            assertThat(env.ledgerForReservation(cancelRes)).isEqualTo(6);
            assertThat(env.seats(t.getId())).isEqualTo(2);
            assertConsistent(t, 4);
            tally(total, outcomes);
        }
        ConcurrencyEnv.record("4b. 6 distinct eventIds per reservation", rounds + "x",
                "1 CONFIRME + 5 DEJA_CONFIRME, 1 LIBERE + 5 IGNORE, 6 ledger rows each; " + total);
    }

    @Test
    void concurrentConfirmationsAndCancellationsOfOneReservation_endReleasedWithSeatsRestoredOnce() throws Exception {
        int rounds = 20;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            Trajet t = env.trajet(4);
            UUID res = hold(t, 2, base);
            hold(t, 1, base);
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int k = 0; k < 3; k++) {
                tasks.add(confirm(res, t, UUID.randomUUID()));
                tasks.add(cancel(res, t, 2, UUID.randomUUID()));
            }

            List<Object> outcomes = ConcurrencyEnv.race(tasks);

            assertOnly(outcomes);
            List<Object> cancels = new ArrayList<>();
            for (int k = 1; k < outcomes.size(); k += 2) {
                cancels.add(outcomes.get(k));
            }
            assertThat(count(cancels, Resultat.LIBERE)).isEqualTo(1);
            assertThat(env.holdStatut(res)).isEqualTo("LIBERE");
            assertThat(env.seats(t.getId())).as("restored once: 4 - 1 other hold").isEqualTo(3);
            assertConsistent(t, 4);
            tally(total, outcomes);
        }
        ConcurrencyEnv.record("4c. 3 confirmations + 3 cancellations, one reservation", rounds + "x",
                "always LIBERE, seats restored once; late confirmations REJETE_TARDIF/CONFIRME/DEJA_CONFIRME; "
                        + total);
    }

    // ------------------------------------------------------------------ 5. cancellation vs expiration

    @Test
    void reservationCancellationRacingExpiration_restoresSeatsOnce() throws Exception {
        int rounds = 25;
        Map<String, Integer> total = new TreeMap<>();
        int cancelWon = 0;
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            Trajet t = env.trajet(4);
            UUID res = hold(t, 2, base);
            hold(t, 1, base.plus(10, ChronoUnit.MINUTES)); // active throughout
            TestClock.set(base.plus(16, ChronoUnit.MINUTES));
            UUID eventId = UUID.randomUUID();

            List<Object> outcomes = raceAlternating(i, cancel(res, t, 2, eventId), expire(t));

            assertOnly(outcomes);
            boolean liberated = outcomes.get(0) == Resultat.LIBERE;
            assertThat(outcomes.get(0)).isIn(Resultat.LIBERE, Resultat.IGNORE);
            assertThat(outcomes.get(1)).as("exactly one of them restores").isEqualTo(liberated ? 0 : 1);
            assertThat(env.holdStatut(res)).isEqualTo(liberated ? "LIBERE" : "EXPIRE");
            assertThat(env.seats(t.getId())).isEqualTo(3);
            assertThat(env.ledger(eventId)).isEqualTo(1);
            assertConsistent(t, 4);
            cancelWon += liberated ? 1 : 0;
            tally(total, outcomes);
        }
        ConcurrencyEnv.record("5. reservation cancelled vs expiration", rounds + "x",
                "never double-restored (seats always 3); cancel won " + cancelWon + ", expiration won "
                        + (rounds - cancelWon) + "; " + total);
    }

    @Test
    void reservationCancellationVersusExpiration_bothForcedOrders() throws Exception {
        for (boolean cancelFirst : new boolean[] {true, false}) {
            Instant base = base();
            Trajet t = env.trajet(4);
            UUID res = hold(t, 2, base);
            hold(t, 1, base.plus(10, ChronoUnit.MINUTES));
            TestClock.set(base.plus(16, ChronoUnit.MINUTES));
            UUID eventId = UUID.randomUUID();

            Object[] r = cancelFirst ? forcedOrder(cancel(res, t, 2, eventId), expire(t))
                    : forcedOrder(expire(t), cancel(res, t, 2, eventId));

            assertThat(r[cancelFirst ? 0 : 1]).isEqualTo(cancelFirst ? Resultat.LIBERE : Resultat.IGNORE);
            assertThat(r[cancelFirst ? 1 : 0]).isEqualTo(cancelFirst ? 0 : 1);
            assertThat(env.holdStatut(res)).isEqualTo(cancelFirst ? "LIBERE" : "EXPIRE");
            assertThat(env.seats(t.getId())).as("restored exactly once").isEqualTo(3);
            assertThat(env.ledger(eventId)).isEqualTo(1);
            assertConsistent(t, 4);
        }
        ConcurrencyEnv.record("5b. reservation cancel vs expiration (both orders forced)", "2 orders",
                "cancel first: LIBERE + expiration 0; expiration first: 1 + cancel IGNORE; seats 3 in both");
    }

    @Test
    void confirmationVersusExpirationAfterExpiry_bothForcedOrders() throws Exception {
        for (boolean confirmFirst : new boolean[] {true, false}) {
            Instant base = base();
            Trajet t = env.trajet(3);
            UUID res = hold(t, 2, base);
            hold(t, 1, base.plus(10, ChronoUnit.MINUTES));
            TestClock.set(base.plus(15, ChronoUnit.MINUTES).plus(1, ChronoUnit.MICROS));
            UUID eventId = UUID.randomUUID();

            Object[] r = confirmFirst ? forcedOrder(confirm(res, t, eventId), expire(t))
                    : forcedOrder(expire(t), confirm(res, t, eventId));

            assertThat(r[confirmFirst ? 0 : 1]).isEqualTo(Resultat.REJETE_TARDIF);
            assertThat(r[confirmFirst ? 1 : 0]).isEqualTo(confirmFirst ? 0 : 1);
            assertThat(env.holdStatut(res)).isEqualTo("EXPIRE");
            assertThat(env.seats(t.getId())).isEqualTo(2);
            assertThat(env.ledger(eventId)).isEqualTo(1);
            assertConsistent(t, 3);
        }
        ConcurrencyEnv.record("3d. confirmation vs expiration after expiry (both orders forced)", "2 orders",
                "REJETE_TARDIF in both; the hold is expired once (by the confirmation path or the worker)");
    }

    // ------------------------------------------------------------------ 6. trip cancellation vs confirmation

    @Test
    void tripCancellationCommittingFirst_rejectsTheConfirmation_andTheTripNeverReopens() throws Exception {
        Instant base = base();
        Trajet t = env.trajet(2);
        UUID res = hold(t, 1, base);
        UUID eventId = UUID.randomUUID();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Object> confirmation = tx.execute(status -> {
                trajets.annulerTrajet(t.getId(), t.getConducteurId()); // locks the trip, uncommitted
                Future<Object> f = pool.submit(() -> {
                    try {
                        return events.confirmer(confirmed(res, t, eventId));
                    } catch (Throwable e) {
                        return e;
                    }
                });
                assertThat(env.awaitLockWaiters(1, 10)).as("confirmation queued behind the cancellation").isTrue();
                return f;
            });
            Object outcome = confirmation.get(30, TimeUnit.SECONDS);

            assertThat(outcome).isInstanceOf(EvenementReservationRejeteException.class);
            assertThat(((Throwable) outcome).getMessage()).contains("ANNULE");
            assertThat(env.statut(t.getId())).isEqualTo("ANNULE");
            assertThat(env.holdStatut(res)).isEqualTo("ACTIF");
            assertThat(env.ledger(eventId)).isZero();
            assertThat(env.seats(t.getId())).isEqualTo(1);

            // the hold then expires: its seat comes back, the cancelled trip is NOT reopened
            TestClock.set(base.plus(16, ChronoUnit.MINUTES));
            assertThat(expiration.expirerPourTrajet(t.getId())).isEqualTo(1);
            assertThat(env.seats(t.getId())).isEqualTo(2);
            assertThat(env.statut(t.getId())).isEqualTo("ANNULE");
            assertThat(env.holdStatut(res)).isEqualTo("EXPIRE");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }
        ConcurrencyEnv.record("6a. trip cancel commits first, confirmation queued (forced)", "1x",
                "confirmation refused (EvenementReservationRejete, trip ANNULE), hold ACTIF, no ledger row; "
                        + "later expiration restores the seat, trip stays ANNULE");
    }

    @Test
    void confirmationCommittingFirst_thenTripCancellation_keepsTheConfirmedHold() throws Exception {
        Instant base = base();
        Trajet t = env.trajet(2);
        UUID res = hold(t, 2, base); // trip COMPLET
        UUID eventId = UUID.randomUUID();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Object> cancellation = tx.execute(status -> {
                assertThat(events.confirmer(confirmed(res, t, eventId))).isEqualTo(Resultat.CONFIRME); // uncommitted
                Future<Object> f = pool.submit(() -> {
                    try {
                        return trajets.annulerTrajet(t.getId(), t.getConducteurId());
                    } catch (Throwable e) {
                        return e;
                    }
                });
                assertThat(env.awaitLockWaiters(1, 10)).as("trip cancellation queued behind the confirmation").isTrue();
                return f;
            });
            assertThat(cancellation.get(30, TimeUnit.SECONDS)).isNotInstanceOf(Throwable.class);

            assertThat(env.statut(t.getId())).isEqualTo("ANNULE");
            assertThat(env.holdStatut(res)).isEqualTo("CONFIRME");
            assertThat(env.ledger(eventId)).isEqualTo(1);
            assertThat(env.seats(t.getId())).isZero();

            // the passenger's cancellation later gives the seats back, but a cancelled trip is never reopened
            assertThat(events.annuler(cancelled(res, t, 2, UUID.randomUUID()))).isEqualTo(Resultat.LIBERE);
            assertThat(env.seats(t.getId())).isEqualTo(2);
            assertThat(env.statut(t.getId())).isEqualTo("ANNULE");
            assertThat(env.holdStatut(res)).isEqualTo("LIBERE");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }
        ConcurrencyEnv.record("6b. confirmation commits first, trip cancel queued (forced)", "1x",
                "hold CONFIRME + ledger row, trip ANNULE; later reservation cancel restores seats, trip stays ANNULE");
    }

    @Test
    void tripCancellationRacingConfirmation_alwaysEndsCancelledAndConsistent() throws Exception {
        int rounds = 20;
        int confirmedFirst = 0;
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            Trajet t = env.trajet(2);
            UUID res = hold(t, 2, base); // COMPLET: a reopening bug would show as PUBLIE
            UUID eventId = UUID.randomUUID();

            List<Object> outcomes = raceAlternating(i, confirm(res, t, eventId),
                    () -> trajets.annulerTrajet(t.getId(), t.getConducteurId()));

            assertThat(outcomes.get(1)).as("trip cancellation always succeeds").isNotInstanceOf(Throwable.class);
            boolean confirmed = outcomes.get(0) == Resultat.CONFIRME;
            if (!confirmed) {
                assertThat(outcomes.get(0)).isInstanceOf(EvenementReservationRejeteException.class);
            }
            assertThat(env.statut(t.getId())).isEqualTo("ANNULE");
            assertThat(env.holdStatut(res)).isEqualTo(confirmed ? "CONFIRME" : "ACTIF");
            assertThat(env.ledger(eventId)).isEqualTo(confirmed ? 1 : 0);
            assertThat(env.seats(t.getId())).isZero();
            confirmedFirst += confirmed ? 1 : 0;
        }
        ConcurrencyEnv.record("6c. trip cancel vs confirmation (free race)", rounds + "x",
                "always ANNULE, seats 0; confirmation first " + confirmedFirst + ", cancellation first "
                        + (rounds - confirmedFirst));
    }

    // ------------------------------------------------------------------ 7. failure after mutation

    @Test
    void failureWritingTheLedger_rollsBackTheWholeEvent_andRetrySucceeds() {
        Instant base = base();
        Trajet t = env.trajet(4);
        UUID cancelRes = hold(t, 2, base);
        UUID confirmRes = hold(t, 1, base);
        assertThat(env.seats(t.getId())).isEqualTo(1);

        // cancellation: seats restored and hold released (flushed) before the ledger write fails
        UUID cancelEvent = UUID.randomUUID();
        FaultInjection.armLedger(cancelEvent, new IllegalStateException("panne ecriture ledger"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> events.annuler(cancelled(cancelRes, t, 2, cancelEvent)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(env.seats(t.getId())).isEqualTo(1);
        assertThat(env.holdStatut(cancelRes)).isEqualTo("ACTIF");
        assertThat(env.ledger(cancelEvent)).isZero();
        assertThat(events.annuler(cancelled(cancelRes, t, 2, cancelEvent))).isEqualTo(Resultat.LIBERE);
        assertThat(env.seats(t.getId())).isEqualTo(3);
        assertThat(env.ledger(cancelEvent)).isEqualTo(1);
        assertThat(events.annuler(cancelled(cancelRes, t, 2, cancelEvent))).isEqualTo(Resultat.DOUBLON);
        assertThat(env.seats(t.getId())).isEqualTo(3);

        // confirmation: hold CONFIRME flushed before the ledger write fails
        UUID confirmEvent = UUID.randomUUID();
        FaultInjection.armLedger(confirmEvent, new IllegalStateException("panne ecriture ledger"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> events.confirmer(confirmed(confirmRes, t, confirmEvent)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(env.holdStatut(confirmRes)).isEqualTo("ACTIF");
        assertThat(env.ledger(confirmEvent)).isZero();
        assertThat(events.confirmer(confirmed(confirmRes, t, confirmEvent))).isEqualTo(Resultat.CONFIRME);
        assertThat(env.holdStatut(confirmRes)).isEqualTo("CONFIRME");
        assertThat(env.ledger(confirmEvent)).isEqualTo(1);
        assertConsistent(t, 4);
        ConcurrencyEnv.record("7a. ledger write fails after seat/hold mutation", "2 events",
                "full rollback (seats, hold state, ledger); retry applies once; redelivery = DOUBLON");
    }

    @Test
    void failureAfterSeatRestorationInExpiration_rollsBackAndTheRetrySucceeds() {
        Instant base = base();
        Trajet t = env.trajet(3);
        UUID a = hold(t, 2, base);
        hold(t, 1, base.plus(10, ChronoUnit.MINUTES));
        TestClock.set(base.plus(16, ChronoUnit.MINUTES));
        assertThat(env.seats(t.getId())).isZero();

        FaultInjection.armExpirationSave(t.getId(), new IllegalStateException("panne apres restitution"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> expiration.expirerPourTrajet(t.getId()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(env.seats(t.getId())).as("seat restoration rolled back").isZero();
        assertThat(env.statut(t.getId())).isEqualTo("COMPLET");
        assertThat(env.holdStatut(a)).isEqualTo("ACTIF");

        assertThat(expiration.expirerPourTrajet(t.getId())).isEqualTo(1);
        assertThat(env.seats(t.getId())).isEqualTo(2);
        assertThat(env.statut(t.getId())).isEqualTo("PUBLIE");
        assertThat(env.holdStatut(a)).isEqualTo("EXPIRE");
        assertConsistent(t, 3);

        // the scheduler isolates such a failure: the other trip is processed, the failed one on the next pass
        Trajet bad = env.trajet(2);
        Trajet good = env.trajet(2);
        TestClock.set(base);
        UUID badRes = hold(bad, 2, base);
        UUID goodRes = hold(good, 2, base);
        TestClock.set(base.plus(16, ChronoUnit.MINUTES));
        FaultInjection.armExpirationSave(bad.getId(), new IllegalStateException("panne"));
        Bilan first = scheduler.executer();
        assertThat(first).isEqualTo(new Bilan(1, 1, 1));
        assertThat(env.holdStatut(goodRes)).isEqualTo("EXPIRE");
        assertThat(env.holdStatut(badRes)).isEqualTo("ACTIF");
        assertThat(env.seats(bad.getId())).isZero();
        assertThat(scheduler.executer()).isEqualTo(new Bilan(1, 1, 0));
        assertThat(env.holdStatut(badRes)).isEqualTo("EXPIRE");
        assertThat(env.seats(bad.getId())).isEqualTo(2);
        ConcurrencyEnv.record("7b. expiration fails after seat restoration", "2 cases",
                "seats/hold rolled back, retry ok; scheduler: failed trip skipped (echecs=1), next pass recovers it");
    }

    // ------------------------------------------------------------------ 8. scheduler vs a locked trip

    @Test
    void schedulerEncounteringALockedTrip_timesOutOnlyThatTrip_andRecoversOnTheNextPass() throws Exception {
        Instant base = base();
        Trajet locked = env.trajet(2);
        Trajet other1 = env.trajet(2);
        Trajet other2 = env.trajet(2);
        UUID lockedHold = hold(locked, 2, base);
        UUID hold1 = hold(other1, 2, base);
        UUID hold2 = hold(other2, 2, base);
        TestClock.set(base.plus(16, ChronoUnit.MINUTES));
        long timeoutsBefore = env.lockTimeouts();

        Bilan first;
        long elapsedMs;
        try (RowLockHolder holder = new RowLockHolder(env, locked.getId())) {
            long start = System.nanoTime();
            first = scheduler.executer();
            elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }

        assertThat(first).as("only the locked trip failed").isEqualTo(new Bilan(2, 2, 1));
        assertThat(elapsedMs).as("one session lock wait (5 s)").isBetween(4_500L, 10_000L);
        assertThat(env.lockTimeouts() - timeoutsBefore).isEqualTo(1);
        assertThat(env.holdStatut(hold1)).isEqualTo("EXPIRE");
        assertThat(env.holdStatut(hold2)).isEqualTo("EXPIRE");
        assertThat(env.seats(other1.getId())).isEqualTo(2);
        assertThat(env.seats(other2.getId())).isEqualTo(2);
        assertThat(env.holdStatut(lockedHold)).as("nothing partially applied").isEqualTo("ACTIF");
        assertThat(env.seats(locked.getId())).isZero();
        assertThat(env.statut(locked.getId())).isEqualTo("COMPLET");

        Bilan second = scheduler.executer(); // lock released: recovery
        assertThat(second).isEqualTo(new Bilan(1, 1, 0));
        assertThat(env.holdStatut(lockedHold)).isEqualTo("EXPIRE");
        assertThat(env.seats(locked.getId())).isEqualTo(2);
        assertThat(env.statut(locked.getId())).isEqualTo("PUBLIE");
        assertThat(scheduler.executer()).as("nothing left, idempotent").isEqualTo(new Bilan(0, 0, 0));
        ConcurrencyEnv.record("8. scheduler pass with one trip row-locked", "1x",
                "pass 1: " + first + " in " + elapsedMs + " ms (5 s lock wait, others expired); pass 2: " + second
                        + " (recovered); pass 3 idempotent");
    }
}
