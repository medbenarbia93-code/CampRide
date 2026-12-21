package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.exception.BlocageConflitException;
import tn.esprit.campride.carpooling.exception.PlacesInsuffisantesException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService.Resultat;
import tn.esprit.campride.carpooling.service.ITrajetService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Seat blocking against real MySQL 8.4 / InnoDB: the production application (Flyway-managed schema, ddl-auto=validate)
 * with real repositories, services and transactions, every worker on its own pooled connection and transaction.
 */
class MySqlSeatBlockingConcurrencyIT {

    private static ConcurrencyEnv env;
    private static IBlocagePlacesService blocages;
    private static ITrajetService trajets;

    @BeforeAll
    static void start() {
        env = new ConcurrencyEnv();
        blocages = env.bean(IBlocagePlacesService.class);
        trajets = env.bean(ITrajetService.class);
    }

    @AfterAll
    static void stop() {
        try {
            assertThat(env.deadlocks()).as("InnoDB deadlocks").isZero();
            assertThat(env.lockTimeouts()).as("InnoDB lock wait timeouts").isZero();
        } finally {
            env.close();
            ConcurrencyEnv.writeReport("mysql-concurrency-report.txt");
        }
    }

    private static Map<String, Integer> classes(List<Object> outcomes) {
        Map<String, Integer> m = new TreeMap<>();
        for (Object o : outcomes) {
            m.merge(o instanceof Throwable t ? t.getClass().getSimpleName() : "ok", 1, Integer::sum);
        }
        return m;
    }

    private static void assertOnlyExpected(List<Object> outcomes, Class<?>... allowed) {
        for (Throwable t : ConcurrencyEnv.failures(outcomes)) {
            assertThat(ConcurrencyEnv.isLockFailure(t)).as("deadlock / lock timeout: " + t).isFalse();
            assertThat(t).isInstanceOfAny(allowed);
        }
    }

    private static Callable<Object> block(UUID trajet, UUID reservation, int places) {
        return () -> blocages.bloquerPlaces(trajet, ConcurrencyEnv.req(reservation, places));
    }

    @Test
    void twoConcurrentRequestsForTheLastSeat_exactlyOneSucceeds() throws Exception {
        int rounds = 25;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Trajet t = env.trajet(1);
            List<Object> outcomes = ConcurrencyEnv.race(List.of(block(t.getId(), UUID.randomUUID(), 1),
                    block(t.getId(), UUID.randomUUID(), 1)));

            assertThat(ConcurrencyEnv.successes(outcomes)).isEqualTo(1);
            assertOnlyExpected(outcomes, PlacesInsuffisantesException.class);
            assertThat(env.seats(t.getId())).isZero();
            assertThat(env.statut(t.getId())).isEqualTo("COMPLET");
            assertThat(env.holds(t.getId())).isEqualTo(1);
            classes(outcomes).forEach((k, v) -> total.merge(k, v, Integer::sum));
        }
        ConcurrencyEnv.record("1. two requests, last seat", rounds + "x", total.toString());
    }

    @Test
    void sixConcurrentRequestsForThreeSeats_exactlyThreeSucceed() throws Exception {
        int rounds = 15;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Trajet t = env.trajet(3);
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int k = 0; k < 6; k++) {
                tasks.add(block(t.getId(), UUID.randomUUID(), 1));
            }
            List<Object> outcomes = ConcurrencyEnv.race(tasks);

            assertThat(ConcurrencyEnv.successes(outcomes)).isEqualTo(3);
            assertOnlyExpected(outcomes, PlacesInsuffisantesException.class);
            assertThat(env.seats(t.getId())).isZero();
            assertThat(env.statut(t.getId())).isEqualTo("COMPLET");
            assertThat(env.holds(t.getId())).isEqualTo(3);
            assertThat(env.heldSeats(t.getId())).isEqualTo(3);
            classes(outcomes).forEach((k, v) -> total.merge(k, v, Integer::sum));
        }
        ConcurrencyEnv.record("2. six requests, three seats", rounds + "x", total.toString());
    }

    @Test
    void fiveSimultaneousIdenticalReservations_oneHold_seatsDeductedOnce() throws Exception {
        int rounds = 15;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Trajet t = env.trajet(4);
            UUID reservation = UUID.randomUUID();
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int k = 0; k < 5; k++) {
                tasks.add(block(t.getId(), reservation, 2));
            }
            List<Object> outcomes = ConcurrencyEnv.race(tasks);

            assertOnlyExpected(outcomes); // none expected: every retry must succeed
            assertThat(ConcurrencyEnv.successes(outcomes)).isEqualTo(5);
            List<Resultat> results = outcomes.stream().map(o -> (Resultat) o).toList();
            assertThat(results).filteredOn(Resultat::cree).hasSize(1);
            assertThat(results).extracting(r -> r.blocage().getBlocageId())
                    .containsOnly(results.get(0).blocage().getBlocageId());
            assertThat(env.seats(t.getId())).isEqualTo(2);
            assertThat(env.statut(t.getId())).isEqualTo("PUBLIE");
            assertThat(env.holdsForReservation(reservation)).isEqualTo(1);
            classes(outcomes).forEach((k, v) -> total.merge(k, v, Integer::sum));
        }
        ConcurrencyEnv.record("3. five identical reservationId requests", rounds + "x",
                total + " (1 created + 4 replays per round)");
    }

    @Test
    void sameReservationOnTwoTrips_oneHold_loserRollsBack() throws Exception {
        int rounds = 25;
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Trajet a = env.trajet(4);
            Trajet b = env.trajet(4);
            UUID reservation = UUID.randomUUID();
            List<Object> outcomes = ConcurrencyEnv.race(List.of(block(a.getId(), reservation, 1),
                    block(b.getId(), reservation, 1)));

            assertThat(ConcurrencyEnv.successes(outcomes)).isEqualTo(1);
            assertOnlyExpected(outcomes, DataIntegrityViolationException.class, BlocageConflitException.class);
            assertThat(env.holdsForReservation(reservation)).isEqualTo(1);
            assertThat((4 - env.seats(a.getId())) + (4 - env.seats(b.getId())))
                    .as("the loser's seat decrement is rolled back").isEqualTo(1);
            assertThat(env.holds(a.getId()) + env.holds(b.getId())).isEqualTo(1);
            classes(outcomes).forEach((k, v) -> total.merge(k, v, Integer::sum));
        }
        ConcurrencyEnv.record("4. same reservationId on two trips", rounds + "x", total.toString());
    }

    @Test
    void concurrentMultiSeatRequests_neverOverbook() throws Exception {
        int rounds = 15;
        int[] sizes = {3, 2, 2, 3, 1, 4};
        Map<String, Integer> total = new TreeMap<>();
        for (int i = 0; i < rounds; i++) {
            Trajet t = env.trajet(7);
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int s : sizes) {
                tasks.add(block(t.getId(), UUID.randomUUID(), s));
            }
            List<Object> outcomes = ConcurrencyEnv.race(tasks);

            assertOnlyExpected(outcomes, PlacesInsuffisantesException.class);
            int granted = 0;
            int smallestRefused = Integer.MAX_VALUE;
            for (int k = 0; k < sizes.length; k++) {
                if (outcomes.get(k) instanceof Throwable) {
                    smallestRefused = Math.min(smallestRefused, sizes[k]);
                } else {
                    granted += sizes[k];
                }
            }
            assertThat(granted).isLessThanOrEqualTo(7);
            assertThat(env.seats(t.getId())).isEqualTo(7 - granted).isGreaterThanOrEqualTo(0);
            assertThat(env.heldSeats(t.getId())).isEqualTo(granted);
            assertThat(env.statut(t.getId())).isEqualTo(granted == 7 ? "COMPLET" : "PUBLIE");
            assertThat(env.seats(t.getId())).as("a refused request must not have fitted at the end")
                    .isLessThan(smallestRefused);
            classes(outcomes).forEach((k, v) -> total.merge(k, v, Integer::sum));
        }
        ConcurrencyEnv.record("5. multi-seat requests {3,2,2,3,1,4} on 7 seats", rounds + "x", total.toString());
    }

    @Test
    void failureAfterSeatDecrement_rollsBackTheWholeTransaction() {
        Trajet t = env.trajet(2);
        UUID reservation = UUID.randomUUID();
        StartupSupport.FaultInjection.arm(reservation, new IllegalStateException("panne apres decrementation"));
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    blocages.bloquerPlaces(t.getId(), ConcurrencyEnv.req(reservation, 2)))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            StartupSupport.FaultInjection.disarm();
        }

        // the trip row was decremented and flushed (it would be COMPLET) before the failure: all of it is rolled back
        assertThat(env.seats(t.getId())).isEqualTo(2);
        assertThat(env.statut(t.getId())).isEqualTo("PUBLIE");
        assertThat(env.holds(t.getId())).isZero();
        assertThat(env.holdsForReservation(reservation)).isZero();
        // and the row lock was released: the very same request now succeeds
        assertThat(blocages.bloquerPlaces(t.getId(), ConcurrencyEnv.req(reservation, 2)).cree()).isTrue();
        assertThat(env.seats(t.getId())).isZero();
        ConcurrencyEnv.record("6. failure after seat decrement", "1x",
                "IllegalStateException; seats, status, holds fully rolled back; retry ok");
    }

    @Test
    void cancellationVersusSeatBlocking_bothSerialOrdersAreConsistent() {
        // cancel first, then block
        Trajet a = env.trajet(1);
        trajets.annulerTrajet(a.getId(), a.getConducteurId());
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                blocages.bloquerPlaces(a.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 1)))
                .isInstanceOf(TrajetStatutInvalideException.class);
        assertThat(env.statut(a.getId())).isEqualTo("ANNULE");
        assertThat(env.seats(a.getId())).isEqualTo(1);
        assertThat(env.holds(a.getId())).isZero();

        // block first, then cancel
        Trajet b = env.trajet(1);
        blocages.bloquerPlaces(b.getId(), ConcurrencyEnv.req(UUID.randomUUID(), 1));
        trajets.annulerTrajet(b.getId(), b.getConducteurId());
        assertThat(env.statut(b.getId())).isEqualTo("ANNULE");
        assertThat(env.seats(b.getId())).isZero();
        assertThat(env.holds(b.getId())).isEqualTo(1);
        ConcurrencyEnv.record("7a. cancel then block / block then cancel (serial)", "1x each",
                "cancel-first: block refused (TrajetStatutInvalide), no hold; block-first: hold kept, trip ANNULE");
    }

    @Test
    void concurrentCancellationAndSeatBlocking_alwaysEndCancelledAndConsistent() throws Exception {
        int rounds = 30;
        int blockFirst = 0;
        int cancelFirst = 0;
        for (int i = 0; i < rounds; i++) {
            Trajet t = env.trajet(1); // blocking the last seat would flip the trip to COMPLET: a lost update shows up
            List<Object> outcomes = ConcurrencyEnv.race(List.of(
                    block(t.getId(), UUID.randomUUID(), 1),
                    () -> trajets.annulerTrajet(t.getId(), t.getConducteurId())));

            assertThat(outcomes.get(1)).as("cancellation always succeeds").isNotInstanceOf(Throwable.class);
            boolean blocked = !(outcomes.get(0) instanceof Throwable);
            if (!blocked) {
                assertThat(outcomes.get(0)).isInstanceOf(TrajetStatutInvalideException.class);
                cancelFirst++;
            } else {
                blockFirst++;
            }
            assertThat(env.statut(t.getId())).as("no lost update on the status").isEqualTo("ANNULE");
            assertThat(env.holds(t.getId())).isEqualTo(blocked ? 1 : 0);
            assertThat(env.seats(t.getId())).isEqualTo(blocked ? 0 : 1);
            assertThat(env.verify.queryForObject("select count(*) from outbox_event where aggregate_id = ? "
                    + "and event_type like '%Cancel%'", Integer.class, t.getId().toString()))
                    .as("exactly one RideCancelled event").isEqualTo(1);
        }
        ConcurrencyEnv.record("7b. concurrent cancel + block (last seat)", rounds + "x",
                "block won " + blockFirst + ", cancel won " + cancelFirst + "; always ANNULE, 1 event");
    }
}
