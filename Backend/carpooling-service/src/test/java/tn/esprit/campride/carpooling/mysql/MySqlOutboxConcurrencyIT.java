package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher;
import tn.esprit.campride.carpooling.mysql.FakeBroker.Delivery;
import tn.esprit.campride.carpooling.mysql.FakeBroker.Outcome;
import tn.esprit.campride.carpooling.mysql.StartupSupport.FaultInjection;
import tn.esprit.campride.carpooling.mysql.StartupSupport.TestClock;
import tn.esprit.campride.carpooling.repository.EtapeRepository;
import tn.esprit.campride.carpooling.repository.OutboxEventRepository;
import tn.esprit.campride.carpooling.service.ITrajetService;
import tn.esprit.campride.carpooling.service.OutboxScheduler;
import tn.esprit.campride.carpooling.service.OutboxScheduler.Bilan;
import tn.esprit.campride.carpooling.service.OutboxService;
import tn.esprit.campride.carpooling.service.OutboxService.Reclamation;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional outbox against real MySQL 8.4 / InnoDB with TWO independent application contexts (two "instances",
 * each with its own pool, services, publisher and scheduler) sharing one Flyway-managed database. Production
 * repositories, services, transactions and scheduler logic are used; only RabbitTemplate.send is mocked (FakeBroker).
 * Time is the application's Clock, driven by the test.
 */
class MySqlOutboxConcurrencyIT {

    private static final Duration CLAIM_TIMEOUT = Duration.ofMinutes(2); // application.yml carpooling.outbox.claim-timeout
    private static final Duration INITIAL_DELAY = Duration.ofSeconds(5);
    private static final Duration MAX_DELAY = Duration.ofMinutes(15);

    private static ConcurrencyEnv envA;
    private static ConfigurableApplicationContext ctxB;
    private static OutboxService outA;
    private static OutboxService outB;
    private static final FakeBroker BROKER = new FakeBroker();
    private static OutboxScheduler schedA;
    private static OutboxScheduler schedB;
    private static ITrajetService trajetsA;
    private static TransactionTemplate tx;

    @BeforeAll
    static void start() {
        envA = new ConcurrencyEnv();
        ctxB = StartupSupport.start(envA.database, "--spring.datasource.hikari.maximum-pool-size=16");
        outA = envA.bean(OutboxService.class);
        outB = ctxB.getBean(OutboxService.class);
        schedA = new OutboxScheduler(outA, publisher("A", Duration.ofSeconds(5)), 50);
        schedB = new OutboxScheduler(outB, publisher("B", Duration.ofSeconds(5)), 50);
        trajetsA = envA.bean(ITrajetService.class);
        tx = new TransactionTemplate(envA.bean(PlatformTransactionManager.class));
    }

    @AfterAll
    static void stop() {
        try {
            assertThat(envA.verify.queryForObject("select count(*) from outbox_event o left join trajet t on "
                    + "t.id = o.aggregate_id where t.id is null", Integer.class))
                    .as("orphan outbox events (no trip)").isZero();
            assertThat(envA.deadlocks()).as("InnoDB deadlocks").isZero();
            assertThat(envA.lockTimeouts()).as("InnoDB lock wait timeouts").isZero();
        } finally {
            try {
                ctxB.close();
            } finally {
                envA.close();
                ConcurrencyEnv.writeReport("mysql-outbox-report.txt");
            }
        }
    }

    @BeforeEach
    void clean() {
        TestClock.reset();
        FaultInjection.disarm();
        BROKER.reset();
        envA.verify.update("delete from outbox_event");
    }

    @AfterEach
    void restore() {
        TestClock.reset();
        FaultInjection.disarm();
        BROKER.reset();
    }

    // ------------------------------------------------------------------ helpers

    private static OutboxMessagePublisher publisher(String instance, Duration confirmTimeout) {
        return new OutboxMessagePublisher(BROKER.template(instance), confirmTimeout);
    }

    private static Instant base() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).plusNanos(123_456_000);
    }

    /** Stores a RidePublished through the production service, inside a business-style transaction. */
    private long ridePublished(Trajet t) {
        tx.executeWithoutResult(s -> outA.enregistrerRidePublished(t));
        return lastEventId(t);
    }

    private long rideCancelled(Trajet t) {
        tx.executeWithoutResult(s -> outA.enregistrerRideCancelled(t));
        return lastEventId(t);
    }

    private long lastEventId(Trajet t) {
        return envA.verify.queryForObject("select max(id) from outbox_event where aggregate_id = ?", Long.class,
                t.getId().toString());
    }

    record Row(long id, UUID eventId, String type, String statut, int attempts, Instant createdAt, Instant nextAttempt,
               String claimedBy, Instant claimedAt, String lastError, Instant publishedAt) {
    }

    private Row row(long id) {
        return envA.verify.queryForObject("select id, event_id, event_type, statut, attempts, created_at, "
                + "next_attempt_at, claimed_by, claimed_at, last_error, published_at from outbox_event where id = ?",
                (rs, n) -> new Row(rs.getLong(1), UUID.fromString(rs.getString(2)), rs.getString(3), rs.getString(4),
                        rs.getInt(5), instant(rs.getObject(6, LocalDateTime.class)),
                        instant(rs.getObject(7, LocalDateTime.class)), rs.getString(8),
                        instant(rs.getObject(9, LocalDateTime.class)), rs.getString(10),
                        instant(rs.getObject(11, LocalDateTime.class))), id);
    }

    /** DATETIME(6) holds the UTC wall time of the instant (Connector/J with serverTimezone=UTC). */
    private static Instant instant(LocalDateTime utcWallTime) {
        return utcWallTime == null ? null : utcWallTime.toInstant(ZoneOffset.UTC);
    }

    private static Optional<Reclamation> claim(OutboxService service) {
        return service.reclamerSuivant(10);
    }

    private static int claims(List<Object> outcomes) {
        return (int) outcomes.stream().filter(o -> o instanceof Optional<?> opt && opt.isPresent()).count();
    }

    private static void assertNoFailure(List<Object> outcomes) {
        for (Throwable t : ConcurrencyEnv.failures(outcomes)) {
            throw new AssertionError("unexpected exception: " + t, t);
        }
    }

    private static List<Callable<Object>> schedulers(int perInstance) {
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < perInstance; i++) {
            tasks.add(() -> schedA.executer());
            tasks.add(() -> schedB.executer());
        }
        return tasks;
    }

    private static int envoyes(List<Object> outcomes) {
        return outcomes.stream().filter(o -> o instanceof Bilan).mapToInt(o -> ((Bilan) o).envoyes()).sum();
    }

    // ------------------------------------------------------------------ 1. workers competing for one event

    @Test
    void manyWorkersAcrossTwoInstances_exactlyOneClaimsAPendingEvent() throws Exception {
        int rounds = 20;
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            TestClock.set(base);
            long id = ridePublished(envA.trajet(2));
            List<Callable<Object>> tasks = new ArrayList<>();
            for (int k = 0; k < 4; k++) {
                tasks.add(() -> claim(outA));
                tasks.add(() -> claim(outB));
            }

            List<Object> outcomes = ConcurrencyEnv.race(tasks);

            assertNoFailure(outcomes);
            assertThat(claims(outcomes)).as("valid claims").isEqualTo(1);
            Reclamation winner = outcomes.stream().map(o -> (Optional<?>) o).filter(Optional::isPresent)
                    .map(o -> (Reclamation) o.get()).findFirst().orElseThrow();
            Row r = row(id);
            assertThat(r.attempts()).isEqualTo(1);
            assertThat(r.claimedBy()).isEqualTo(winner.jeton());
            assertThat(r.claimedAt()).isEqualTo(base);
            assertThat(r.statut()).isEqualTo("EN_ATTENTE");
            assertThat(outA.reclamationValide(id, winner.jeton())).isTrue();
            assertThat(claim(outB)).as("a claimed event is not claimable again").isEmpty();
        }
        ConcurrencyEnv.record("1. 8 workers on 2 instances, one pending event", rounds + "x",
                "exactly 1 claim per round; token stored; attempts=1; no second claim while valid");
    }

    // ------------------------------------------------------------------ 2. many events, many trips

    @Test
    void manyEventsAcrossTrips_noneLostNoneDuplicated_orderedPerTrip() throws Exception {
        int rounds = 6;
        int trips = 8;
        for (int r = 0; r < rounds; r++) {
            envA.verify.update("delete from outbox_event");
            BROKER.reset();
            TestClock.set(base());
            List<Trajet> list = new ArrayList<>();
            for (int i = 0; i < trips; i++) {
                Trajet t = envA.trajet(2);
                list.add(t);
                ridePublished(t);
                rideCancelled(t);
            }

            List<Object> outcomes = ConcurrencyEnv.race(schedulers(3));

            assertNoFailure(outcomes);
            assertThat(envoyes(outcomes)).as("events marked sent, summed over 6 workers").isEqualTo(trips * 2);
            assertThat(envA.verify.queryForObject("select count(*) from outbox_event where statut = 'ENVOYE' "
                    + "and attempts = 1 and claimed_by is null", Integer.class)).isEqualTo(trips * 2);
            assertThat(BROKER.accepted).as("every event accepted exactly once").hasSize(trips * 2);
            assertThat(BROKER.accepted.stream().map(Delivery::eventId).distinct().count()).isEqualTo(trips * 2L);
            for (Trajet t : list) {
                List<String> order = BROKER.accepted.stream().filter(d -> eventTrip(d.eventId()).equals(t.getId()))
                        .map(Delivery::type).toList();
                assertThat(order).containsExactly("RidePublished", "RideCancelled");
            }
        }
        ConcurrencyEnv.record("2. 6 workers on 2 instances, 16 events / 8 trips", rounds + "x",
                "all 16 sent exactly once (attempts=1), none lost, per-trip order Published then Cancelled");
    }

    private UUID eventTrip(UUID eventId) {
        return UUID.fromString(envA.verify.queryForObject("select aggregate_id from outbox_event where event_id = ?",
                String.class, eventId.toString()));
    }

    // ------------------------------------------------------------------ 3. abandoned claims, exact boundaries

    @Test
    void abandonedClaim_isRetakenOnlyAfterTheTimeout_atMicrosecondPrecision() throws Exception {
        int rounds = 10;
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            TestClock.set(base);
            long id = ridePublished(envA.trajet(2));
            Reclamation a = claim(outA).orElseThrow(); // instance A claims, then "dies": no completion ever

            TestClock.set(base.plus(CLAIM_TIMEOUT).minus(1, ChronoUnit.MICROS));
            assertThat(claim(outB)).isEmpty();
            assertThat(outA.reclamationValide(id, a.jeton())).isTrue();

            TestClock.set(base.plus(CLAIM_TIMEOUT)); // exactly the timeout: the claim is still valid (strict <)
            assertThat(claim(outB)).isEmpty();
            assertThat(outA.reclamationValide(id, a.jeton())).isTrue();

            Instant retake = base.plus(CLAIM_TIMEOUT).plus(1, ChronoUnit.MICROS);
            TestClock.set(retake);
            assertThat(outA.reclamationValide(id, a.jeton())).as("stale by time even before anyone retakes").isFalse();
            List<Object> outcomes = ConcurrencyEnv.race(List.of(() -> claim(outA), () -> claim(outB),
                    () -> claim(outA), () -> claim(outB), () -> claim(outA), () -> claim(outB)));

            assertNoFailure(outcomes);
            assertThat(claims(outcomes)).as("exactly one worker retakes").isEqualTo(1);
            Reclamation b = outcomes.stream().map(o -> (Optional<?>) o).filter(Optional::isPresent)
                    .map(o -> (Reclamation) o.get()).findFirst().orElseThrow();
            Row r = row(id);
            assertThat(r.attempts()).isEqualTo(2);
            assertThat(r.claimedBy()).isEqualTo(b.jeton()).isNotEqualTo(a.jeton());
            assertThat(r.claimedAt()).isEqualTo(retake);
            assertThat(outA.reclamationValide(id, a.jeton())).isFalse();
            assertThat(outA.reclamationValide(id, b.jeton())).isTrue();
        }
        ConcurrencyEnv.record("3a. abandoned claim: -1us / exactly / +1us of the 2 min timeout", rounds + "x",
                "claim valid up to and including the timeout; at +1us stale and exactly one of 6 workers retakes it");
    }

    @Test
    void abandonedClaim_isRecoveredByAnotherInstanceScheduler() {
        Instant base = base();
        TestClock.set(base);
        long id = ridePublished(envA.trajet(2));
        Reclamation a = claim(outA).orElseThrow(); // abandoned
        assertThat(schedB.executer()).as("still owned: nothing dispatched").isEqualTo(new Bilan(0, 0));

        TestClock.set(base.plus(CLAIM_TIMEOUT).plus(1, ChronoUnit.MICROS));
        assertThat(schedB.executer()).isEqualTo(new Bilan(1, 0));

        Row r = row(id);
        assertThat(r.statut()).isEqualTo("ENVOYE");
        assertThat(r.attempts()).isEqualTo(2);
        assertThat(r.claimedBy()).isNull();
        assertThat(BROKER.acceptedFor(r.eventId())).extracting(Delivery::instance).containsExactly("B");
        assertThat(outA.marquerEnvoye(id, a.jeton())).as("the dead worker's token is worthless").isFalse();
        ConcurrencyEnv.record("3b. abandoned claim recovered by the other instance", "1x",
                "not dispatched before the timeout; after it instance B sends it, attempts=2, ENVOYE");
    }

    // ------------------------------------------------------------------ 4. stale worker callbacks

    @Test
    void staleWorkerCallbacks_neverOverwriteTheCurrentOwner() throws Exception {
        int rounds = 15;
        for (int i = 0; i < rounds; i++) {
            Instant base = base();
            TestClock.set(base);
            long id = ridePublished(envA.trajet(2));
            Reclamation a = claim(outA).orElseThrow();
            Instant retake = base.plus(CLAIM_TIMEOUT).plus(1, ChronoUnit.MICROS);
            TestClock.set(retake);
            Reclamation b = claim(outB).orElseThrow();

            // stale success and stale failure while B owns the event: both ignored, nothing changes
            Row before = row(id);
            assertThat(outA.marquerEnvoye(id, a.jeton())).isFalse();
            assertThat(outA.marquerEchec(id, a.jeton(), 1, "late failure")).isFalse();
            assertThat(row(id)).isEqualTo(before);

            // race: B completes while A's stale success and failure arrive at the same time
            List<Object> outcomes = ConcurrencyEnv.race(List.of(
                    () -> outB.marquerEnvoye(id, b.jeton()),
                    () -> outA.marquerEnvoye(id, a.jeton()),
                    () -> outA.marquerEchec(id, a.jeton(), 1, "late failure")));
            assertNoFailure(outcomes);
            assertThat(outcomes).containsExactly(true, false, false);
            Row done = row(id);
            assertThat(done.statut()).isEqualTo("ENVOYE");
            assertThat(done.publishedAt()).isEqualTo(retake);
            assertThat(done.lastError()).isNull();
            assertThat(done.claimedBy()).isNull();

            // late callbacks after completion cannot resurrect or un-send it
            assertThat(outA.marquerEchec(id, a.jeton(), 1, "later still")).isFalse();
            assertThat(outB.marquerEchec(id, b.jeton(), 1, "owner too late")).isFalse();
            assertThat(row(id)).isEqualTo(done);
        }
        ConcurrencyEnv.record("4. stale owner's success/failure after a retake", rounds + "x",
                "all stale callbacks return false and change nothing; owner's success applied once (published_at kept)");
    }

    @Test
    void staleFailure_afterTheCurrentOwnerFailed_doesNotTouchTheNextAttempt() {
        Instant base = base();
        TestClock.set(base);
        long id = ridePublished(envA.trajet(2));
        Reclamation a = claim(outA).orElseThrow();
        TestClock.set(base.plus(CLAIM_TIMEOUT).plus(1, ChronoUnit.MICROS));
        Reclamation b = claim(outB).orElseThrow();
        assertThat(outB.marquerEchec(id, b.jeton(), 2, "owner failure")).isTrue();
        Row afterOwner = row(id);
        assertThat(afterOwner.claimedBy()).isNull();
        assertThat(afterOwner.lastError()).isEqualTo("owner failure");

        assertThat(outA.marquerEchec(id, a.jeton(), 1, "stale failure")).isFalse();
        assertThat(outA.marquerEnvoye(id, a.jeton())).isFalse();
        assertThat(row(id)).as("the owner's failure state is intact").isEqualTo(afterOwner);
        ConcurrencyEnv.record("4b. stale callbacks after the owner already failed", "1x",
                "ignored: last_error, next_attempt_at and claim fields keep the owner's values");
    }

    // ------------------------------------------------------------------ 5. per-trip ordering

    @Test
    void sameInstantEvents_stillDispatchInIdOrder_perTrip() throws Exception {
        int rounds = 8;
        for (int r = 0; r < rounds; r++) {
            envA.verify.update("delete from outbox_event");
            BROKER.reset();
            Instant base = base();
            TestClock.set(base); // every event of the round gets the very same created_at / next_attempt_at
            List<Trajet> list = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                Trajet t = envA.trajet(2);
                list.add(t);
                long published = ridePublished(t);
                long cancelled = rideCancelled(t);
                assertThat(row(published).createdAt()).isEqualTo(row(cancelled).createdAt()).isEqualTo(base);
                assertThat(published).isLessThan(cancelled);
            }
            // a cancellation can only be claimed once its predecessor is no longer pending
            Reclamation first = claim(outA).orElseThrow();
            assertThat(first.message().eventType()).isEqualTo("RidePublished");
            Row blockedCancel = row(first.message().id() + 1);
            assertThat(blockedCancel.type()).isEqualTo("RideCancelled");
            envA.verify.update("update outbox_event set claimed_by = null, claimed_at = null, attempts = 0");

            List<Object> outcomes = ConcurrencyEnv.race(schedulers(2));

            assertNoFailure(outcomes);
            assertThat(envoyes(outcomes)).isEqualTo(12);
            for (Trajet t : list) {
                List<String> order = BROKER.accepted.stream().filter(d -> eventTrip(d.eventId()).equals(t.getId()))
                        .map(Delivery::type).toList();
                assertThat(order).containsExactly("RidePublished", "RideCancelled");
            }
        }
        ConcurrencyEnv.record("5. RidePublished before RideCancelled, equal timestamps", rounds + "x",
                "identical created_at; order decided by the increasing id; accepted order Published, Cancelled per trip");
    }

    // ------------------------------------------------------------------ 6. backoff blocks the trip, not others

    @Test
    void anEventInBackoff_blocksItsTripSuccessors_whileOtherTripsProgress() {
        Instant base = base();
        TestClock.set(base);
        Trajet blocked = envA.trajet(2);
        Trajet free = envA.trajet(2);
        long b1 = ridePublished(blocked);
        long b2 = rideCancelled(blocked);
        long f1 = ridePublished(free);
        long f2 = rideCancelled(free);
        UUID failing = row(b1).eventId();
        BROKER.script = d -> d.eventId().equals(failing) ? Outcome.NACK : Outcome.ACK;

        Bilan first = schedA.executer();

        assertThat(first).isEqualTo(new Bilan(2, 1)); // the free trip's two events sent; one failure
        assertThat(row(f1).statut()).isEqualTo("ENVOYE");
        assertThat(row(f2).statut()).isEqualTo("ENVOYE");
        Row failed = row(b1);
        assertThat(failed.statut()).isEqualTo("EN_ATTENTE");
        assertThat(failed.attempts()).isEqualTo(1);
        assertThat(failed.nextAttempt()).isEqualTo(base.plus(INITIAL_DELAY));
        Row successor = row(b2);
        assertThat(successor.attempts()).as("successor never even claimed").isZero();
        assertThat(successor.statut()).isEqualTo("EN_ATTENTE");

        TestClock.set(base.plus(INITIAL_DELAY).minus(1, ChronoUnit.MICROS)); // still in backoff
        assertThat(schedB.executer()).isEqualTo(new Bilan(0, 0));
        assertThat(row(b2).attempts()).isZero();

        BROKER.script = d -> Outcome.ACK;
        TestClock.set(base.plus(INITIAL_DELAY)); // exactly due
        assertThat(schedB.executer()).isEqualTo(new Bilan(2, 0));
        assertThat(BROKER.accepted.stream().filter(d -> eventTrip(d.eventId()).equals(blocked.getId()))
                .map(Delivery::type)).containsExactly("RidePublished", "RideCancelled");
        assertThat(row(b1).attempts()).isEqualTo(2);
        ConcurrencyEnv.record("6. earlier event in backoff vs later event / other trip", "1x",
                "successor untouched (attempts 0) while predecessor backs off; other trip fully sent; "
                        + "due at exactly next_attempt_at: predecessor then successor");
    }

    // ------------------------------------------------------------------ 7. failures, backoff, stable eventId

    @Test
    void publishingFailures_scheduleExponentialBackoff_withAStableEventId() {
        Map<String, String> seen = new TreeMap<>();
        for (Outcome mode : new Outcome[] {Outcome.THROW, Outcome.NACK, Outcome.RETURNED, Outcome.TIMEOUT}) {
            envA.verify.update("delete from outbox_event");
            BROKER.reset();
            Instant base = base();
            TestClock.set(base);
            long id = ridePublished(envA.trajet(2));
            UUID eventId = row(id).eventId();
            String payload = envA.verify.queryForObject("select payload from outbox_event where id = ?", String.class,
                    id);
            OutboxScheduler scheduler = new OutboxScheduler(outA,
                    publisher("T", mode == Outcome.TIMEOUT ? Duration.ofMillis(250) : Duration.ofSeconds(5)), 50);
            BROKER.script = d -> mode;

            Instant now = base;
            for (int attempt = 1; attempt <= 12; attempt++) {
                TestClock.set(now);
                assertThat(scheduler.executer()).as("attempt " + attempt).isEqualTo(new Bilan(0, 1));
                Row r = row(id);
                Duration expected = INITIAL_DELAY.multipliedBy(1L << (attempt - 1));
                if (expected.compareTo(MAX_DELAY) > 0) {
                    expected = MAX_DELAY;
                }
                assertThat(r.attempts()).isEqualTo(attempt);
                assertThat(r.statut()).isEqualTo("EN_ATTENTE");
                assertThat(r.claimedBy()).isNull();
                assertThat(r.nextAttempt()).as("backoff after attempt " + attempt).isEqualTo(now.plus(expected));
                assertThat(r.lastError()).isNotBlank();
                assertThat(r.eventId()).isEqualTo(eventId);
                // not due one microsecond early
                TestClock.set(r.nextAttempt().minus(1, ChronoUnit.MICROS));
                assertThat(scheduler.executer()).isEqualTo(new Bilan(0, 0));
                now = r.nextAttempt();
            }
            assertThat(BROKER.attemptsFor(eventId)).as("same eventId on every retry").hasSize(12);
            assertThat(envA.verify.queryForObject("select payload from outbox_event where id = ?", String.class, id))
                    .isEqualTo(payload);
            assertThat(BROKER.accepted).isEmpty();

            // the broker recovers: the very same event is delivered, with its original id
            BROKER.script = d -> Outcome.ACK;
            TestClock.set(now);
            assertThat(scheduler.executer()).isEqualTo(new Bilan(1, 0));
            Row done = row(id);
            assertThat(done.statut()).isEqualTo("ENVOYE");
            assertThat(done.attempts()).isEqualTo(13);
            assertThat(done.lastError()).isNull();
            assertThat(BROKER.acceptedFor(eventId)).hasSize(1);
            seen.put(mode.name(), row(id).statut());
        }
        ConcurrencyEnv.record("7. publisher throws / negative confirm / unroutable return / confirm timeout", "4 modes x 12",
                "backoff 5s,10s,...,640s then capped at 15 min; not retried 1us early; same eventId and payload; "
                        + "delivered once the broker recovers (attempts=13) " + seen);
    }

    // ------------------------------------------------------------------ 8. success then database failure

    @Test
    void successfulPublicationFollowedByDatabaseFailure_isRecoveredWithTheOriginalEventId() {
        Instant base = base();
        TestClock.set(base);
        long id = ridePublished(envA.trajet(2));
        UUID eventId = row(id).eventId();

        FaultInjection.arm(OutboxEventRepository.class, "markSent", a -> true,
                new IllegalStateException("panne base apres publication"));
        assertThatThrownBy(schedA::executer).isInstanceOf(IllegalStateException.class);

        assertThat(BROKER.acceptedFor(eventId)).as("the broker did get it").hasSize(1);
        Row stuck = row(id);
        assertThat(stuck.statut()).as("but the database does not know").isEqualTo("EN_ATTENTE");
        assertThat(stuck.attempts()).isEqualTo(1);
        assertThat(stuck.claimedBy()).isNotNull();

        TestClock.set(base.plus(CLAIM_TIMEOUT)); // claim still valid: no duplicate yet
        assertThat(schedB.executer()).isEqualTo(new Bilan(0, 0));
        assertThat(BROKER.acceptedFor(eventId)).hasSize(1);

        TestClock.set(base.plus(CLAIM_TIMEOUT).plus(1, ChronoUnit.MICROS));
        assertThat(schedB.executer()).isEqualTo(new Bilan(1, 0));
        Row recovered = row(id);
        assertThat(recovered.statut()).isEqualTo("ENVOYE");
        assertThat(recovered.attempts()).isEqualTo(2);
        assertThat(recovered.eventId()).isEqualTo(eventId);
        assertThat(BROKER.acceptedFor(eventId)).as("at-least-once: delivered twice with the SAME eventId")
                .hasSize(2).extracting(Delivery::instance).containsExactly("A", "B");
        ConcurrencyEnv.record("8. broker accepted, then markSent fails", "1x",
                "event stays pending+claimed (no duplicate while the claim is valid); after the timeout it is resent "
                        + "with the original eventId (2 deliveries) and marked ENVOYE");
    }

    // ------------------------------------------------------------------ 9. claim expires during an in-flight publication

    @Test
    void claimExpiringDuringAnInFlightPublication_duplicatesAndReordersDeliveries() throws Exception {
        Instant base = base();
        TestClock.set(base);
        Trajet t = envA.trajet(2);
        long e1 = ridePublished(t);
        long e2 = rideCancelled(t);
        UUID id1 = row(e1).eventId();
        UUID id2 = row(e2).eventId();

        CountDownLatch inFlight = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BROKER.beforeOutcome = d -> {
            if (d.instance().equals("A") && d.eventId().equals(id1)) {
                inFlight.countDown();
                try {
                    release.await(60, TimeUnit.SECONDS); // A's publication is in flight
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Bilan> workerA = pool.submit(schedA::executer);
            assertThat(inFlight.await(30, TimeUnit.SECONDS)).as("A is publishing E1").isTrue();

            TestClock.set(base.plus(CLAIM_TIMEOUT).plus(1, ChronoUnit.MICROS)); // A's claim lapses mid-flight
            Bilan b = schedB.executer(); // B retakes E1, publishes it, then E2
            assertThat(b).isEqualTo(new Bilan(2, 0));

            release.countDown(); // A's slow publication finally completes
            Bilan a = workerA.get(60, TimeUnit.SECONDS);
            assertThat(a).as("A's completion is ignored: it lost the claim").isEqualTo(new Bilan(0, 0));
        } finally {
            release.countDown();
            pool.shutdownNow();
            pool.awaitTermination(30, TimeUnit.SECONDS);
        }

        List<String> order = BROKER.accepted.stream().map(d -> d.type() + "@" + d.instance()).toList();
        assertThat(order).as("broker acceptance order").containsExactly("RidePublished@B", "RideCancelled@B",
                "RidePublished@A");
        assertThat(BROKER.acceptedFor(id1)).extracting(Delivery::eventId).containsOnly(id1).hasSize(2);
        assertThat(BROKER.acceptedFor(id2)).hasSize(1);
        Row r1 = row(e1);
        assertThat(r1.statut()).isEqualTo("ENVOYE");
        assertThat(r1.attempts()).isEqualTo(2);
        assertThat(r1.publishedAt()).as("B's completion, not overwritten by A")
                .isEqualTo(base.plus(CLAIM_TIMEOUT).plus(1, ChronoUnit.MICROS));
        assertThat(row(e2).statut()).isEqualTo("ENVOYE");
        ConcurrencyEnv.record("9. claim expires while A's publication is in flight", "1x",
                "DOCUMENTED LIMIT: broker accepted " + order + " -> duplicate delivery of E1 (same eventId) AFTER E2; "
                        + "DB state stays correct (A's late markSent ignored). Consumers must be idempotent and "
                        + "tolerate a stale duplicate of an earlier event");
    }

    // ------------------------------------------------------------------ 10. rollback of trip publication / cancellation

    private TrajetRequestDTO publication(Trajet existing) {
        TrajetRequestDTO dto = new TrajetRequestDTO();
        dto.setVehiculeId(existing.getVehicule().getId());
        dto.setDepart("Sfax");
        dto.setDestination("Sousse");
        dto.setDateDepart(LocalDateTime.now().plusDays(3));
        dto.setPrixParPlace(new BigDecimal("12.50"));
        dto.setPlacesTotales(3);
        return dto;
    }

    private int trips(UUID conducteur) {
        return envA.verify.queryForObject("select count(*) from trajet where conducteur_id = ?", Integer.class,
                conducteur.toString());
    }

    private int outboxRows() {
        return envA.verify.queryForObject("select count(*) from outbox_event", Integer.class);
    }

    @Test
    void failuresAroundTheOutboxWrite_leaveNoOrphanEvent_andNoHalfPublishedTrip() {
        Trajet owner = envA.trajet(2); // only used for its vehicle and driver
        UUID driver = owner.getConducteurId();
        int tripsBefore = trips(driver);
        int stopsBefore = envA.verify.queryForObject("select count(*) from etape", Integer.class);
        int eventsBefore = outboxRows();

        // (a) the outbox write itself fails: the trip is rolled back
        FaultInjection.arm(OutboxEventRepository.class, "saveAndFlush", a -> true,
                new IllegalStateException("panne ecriture outbox"));
        assertThatThrownBy(() -> trajetsA.publierTrajet(driver, publication(owner)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(trips(driver)).isEqualTo(tripsBefore);
        assertThat(outboxRows()).isEqualTo(eventsBefore);

        // (b) failure AFTER the outbox row was written and flushed (building the response): everything rolls back
        FaultInjection.arm(EtapeRepository.class, "findByTrajetIdOrderByOrdreAsc", a -> true,
                new IllegalStateException("panne apres ecriture outbox"));
        assertThatThrownBy(() -> trajetsA.publierTrajet(driver, publication(owner)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(trips(driver)).as("trip rolled back with its event").isEqualTo(tripsBefore);
        assertThat(envA.verify.queryForObject("select count(*) from etape", Integer.class)).isEqualTo(stopsBefore);
        assertThat(outboxRows()).as("no orphan RidePublished").isEqualTo(eventsBefore);

        // (c) cancellation failing after its event was written: trip stays PUBLIE, no RideCancelled
        FaultInjection.arm(EtapeRepository.class, "findByTrajetIdOrderByOrdreAsc", a -> true,
                new IllegalStateException("panne apres ecriture outbox"));
        assertThatThrownBy(() -> trajetsA.annulerTrajet(owner.getId(), driver)).isInstanceOf(IllegalStateException.class);
        assertThat(envA.statut(owner.getId())).isEqualTo("PUBLIE");
        assertThat(outboxRows()).isEqualTo(eventsBefore);

        // retries succeed with exactly one event each, attached to an existing trip
        UUID newTrip = trajetsA.publierTrajet(driver, publication(owner)).getId();
        trajetsA.annulerTrajet(owner.getId(), driver);
        assertThat(envA.verify.queryForList("select event_type from outbox_event where aggregate_id = ?",
                String.class, newTrip.toString())).containsExactly("RidePublished");
        assertThat(envA.verify.queryForList("select event_type from outbox_event where aggregate_id = ?",
                String.class, owner.getId().toString())).containsExactly("RideCancelled");
        assertThat(envA.statut(owner.getId())).isEqualTo("ANNULE");
        ConcurrencyEnv.record("10. rollback around the outbox write (publish / cancel)", "3 failures",
                "failure at the outbox write and after it: trip, stops and event all rolled back, no orphan row; "
                        + "retries create exactly one event each");
    }
}
