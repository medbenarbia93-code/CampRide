package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.messaging.ReservationCancelledEvent;
import tn.esprit.campride.carpooling.messaging.ReservationConfirmedEvent;
import tn.esprit.campride.carpooling.messaging.ReservationEventListener;
import tn.esprit.campride.carpooling.messaging.ReservationMessagingConfig;
import tn.esprit.campride.carpooling.mysql.ListenerProbe.Attempt;
import tn.esprit.campride.carpooling.mysql.StartupSupport.FaultInjection;
import tn.esprit.campride.carpooling.mysql.StartupSupport.TestClock;
import tn.esprit.campride.carpooling.service.BlocageExpirationService;
import tn.esprit.campride.carpooling.service.IBlocagePlacesService;
import tn.esprit.campride.carpooling.service.ITrajetService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionListener;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.support.converter.DefaultJackson2JavaTypeMapper;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.TransientDataAccessResourceException;

/**
 * The production reservation consumer against a REAL RabbitMQ 3.13 and MySQL 8.4. Messages are published as raw JSON
 * by a plain AMQP client to campride.events (standing in for Booking Service); the application's own @RabbitListener
 * container, with the production acknowledge / retry / dead-letter settings, delivers them to the real listener,
 * services, repositories and transactions. The listener and the services are never called by the test to simulate a
 * delivery. Services are used only to create fixtures (holds, trip cancellation, an expiration run). Database state
 * is always read back through a separate JDBC connection, broker state from rabbitmqctl.
 */
class RabbitMqReservationConsumerIT {

    private static final String QUEUE = ReservationMessagingConfig.QUEUE;
    private static final String DLQ = ReservationMessagingConfig.DLQ;
    private static final String CONFIRMED = ReservationMessagingConfig.RK_CONFIRMED;
    private static final String CANCELLED = ReservationMessagingConfig.RK_CANCELLED;
    private static final Duration WAIT = Duration.ofSeconds(60);

    private static RabbitMqSupport rabbit;
    private static ConcurrencyEnv env;
    private static IBlocagePlacesService blocages;

    @BeforeAll
    static void start() {
        rabbit = new RabbitMqSupport();
        env = new ConcurrencyEnv(appArgs());
        blocages = env.bean(IBlocagePlacesService.class);
    }

    @AfterAll
    static void stop() {
        try {
            assertThat(env.deadlocks()).as("InnoDB deadlocks").isZero();
        } finally {
            try {
                env.close();
            } finally {
                try {
                    rabbit.close();
                } finally {
                    ConcurrencyEnv.writeReport("rabbitmq-consumer-report.txt");
                }
            }
        }
    }

    private static String[] appArgs() {
        return new String[] {"--spring.rabbitmq.host=" + rabbit.host, "--spring.rabbitmq.port=" + rabbit.amqpPort,
                "--spring.main.sources=" + ListenerProbe.class.getName()};
    }

    @BeforeEach
    void clean() {
        TestClock.reset();
        FaultInjection.disarm();
        env.bean(RabbitAdmin.class).initialize();
        stopConsumers(env.ctx);
        env.bean(RabbitAdmin.class).purgeQueue(QUEUE);
        env.bean(RabbitAdmin.class).purgeQueue(DLQ);
        ListenerProbe.reset();
        startConsumers(env.ctx);
    }

    @AfterEach
    void restore() {
        TestClock.reset();
        FaultInjection.disarm();
        ListenerProbe.afterAttempt = a -> { };
    }

    // ------------------------------------------------------------------ consumers, publishing, waiting

    /** The production listener container (tests start applications with auto-startup off; started explicitly). */
    private static void startConsumers(ConfigurableApplicationContext ctx) {
        ctx.getBean(RabbitListenerEndpointRegistry.class).getListenerContainers().forEach(c -> c.start());
    }

    private static void stopConsumers(ConfigurableApplicationContext ctx) {
        ctx.getBean(RabbitListenerEndpointRegistry.class).getListenerContainers().forEach(c -> c.stop());
    }

    /** Publishes like Booking Service would: persistent JSON to the topic exchange. Returns the message id. */
    private static String publish(String routingKey, String json) {
        return publish(routingKey, json, MessageProperties.CONTENT_TYPE_JSON, null);
    }

    private static String publish(String routingKey, String json, String contentType, String typeId) {
        return publish(ReservationMessagingConfig.EXCHANGE, routingKey, json.getBytes(StandardCharsets.UTF_8),
                contentType, typeId);
    }

    private static String publish(String exchange, String routingKey, byte[] body, String contentType, String typeId) {
        String messageId = UUID.randomUUID().toString();
        var message = MessageBuilder.withBody(body)
                .setContentType(contentType)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setMessageId(messageId);
        if (typeId != null) {
            message.setHeader("__TypeId__", typeId); // what Spring's Jackson2JsonMessageConverter adds when sending
        }
        rabbit.client.send(exchange, routingKey, message.build());
        return messageId;
    }

    private static String confirmed(UUID eventId, UUID reservation, UUID trip) {
        return "{\"eventId\":\"" + eventId + "\",\"occurredAt\":\"" + Instant.now() + "\",\"reservationId\":\""
                + reservation + "\",\"tripId\":\"" + trip + "\"}";
    }

    private static String cancelled(UUID eventId, UUID reservation, UUID trip, int seats) {
        return "{\"eventId\":\"" + eventId + "\",\"occurredAt\":\"" + Instant.now() + "\",\"reservationId\":\""
                + reservation + "\",\"tripId\":\"" + trip + "\",\"nombrePlaces\":" + seats + ",\"motif\":\"test\"}";
    }

    private static void await(String what, BooleanSupplier done) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            if (done.getAsBoolean()) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
        }
        assertThat(done.getAsBoolean()).as(what + " within " + WAIT).isTrue();
    }

    /** Every delivery acknowledged or rejected: nothing ready, nothing unacknowledged. */
    private static void awaitDrained() {
        await("queue drained", () -> {
            var s = rabbit.queueState(QUEUE);
            return s.ready() == 0 && s.unacknowledged() == 0;
        });
    }

    /** Publishes, waits for the listener to succeed once and for the acknowledgement; asserts a single attempt. */
    private static String deliverOk(String routingKey, String json) {
        String id = publish(routingKey, json);
        await("processing of " + json, () -> !ListenerProbe.attempts(id).isEmpty());
        awaitDrained();
        assertThat(ListenerProbe.attempts(id)).hasSize(1).allSatisfy(a -> assertThat(a.failure()).isNull());
        return id;
    }

    /** Publishes, waits for the dead-letter; asserts exactly the three configured attempts, all failed. */
    private static List<Attempt> deliverDead(String routingKey, String json, String reason) {
        int before = dlqDepth();
        String id = publish(routingKey, json);
        await("dead-lettering of " + json, () -> dlqDepth() == before + 1);
        awaitDrained();
        List<Attempt> attempts = ListenerProbe.attempts(id);
        assertThat(ListenerProbe.failures(id)).as("failed processing attempts for " + json).hasSize(3);
        assertThat(attempts).as("listener invocations for " + json).hasSize(3);
        assertThat(attempts).allSatisfy(a -> {
            assertThat(a.failure()).as("failure of " + json).isNotNull();
            assertThat(a.redelivered()).as("retries are in memory, not broker redeliveries").isFalse();
        });
        if (reason != null) {
            assertThat(attempts.get(0).failure().getMessage()).contains(reason);
        }
        return attempts;
    }

    private static int dlqDepth() {
        return rabbit.queueState(DLQ).ready();
    }

    private static Message takeDeadLetter() {
        Message m = rabbit.client.receive(DLQ, 10_000);
        assertThat(m).as("a dead letter").isNotNull();
        return m;
    }

    private static void assertDeadLetter(Message m, String routingKey, String json) {
        assertThat(new String(m.getBody(), StandardCharsets.UTF_8)).as("original payload").isEqualTo(json);
        assertThat(m.getMessageProperties().getReceivedExchange()).isEqualTo(ReservationMessagingConfig.DLX);
        assertThat(m.getMessageProperties().getReceivedRoutingKey())
                .isEqualTo(ReservationMessagingConfig.DLQ_ROUTING_KEY);
        List<Map<String, ?>> deaths = m.getMessageProperties().getXDeathHeader();
        assertThat(deaths).hasSize(1);
        Map<String, ?> death = deaths.get(0);
        assertThat(String.valueOf(death.get("queue"))).isEqualTo(QUEUE);
        assertThat(String.valueOf(death.get("reason"))).isEqualTo("rejected");
        assertThat(String.valueOf(death.get("exchange"))).isEqualTo(ReservationMessagingConfig.EXCHANGE);
        assertThat(String.valueOf(death.get("routing-keys"))).isEqualTo("[" + routingKey + "]");
        assertThat(((Number) death.get("count")).longValue()).as("one rejection, whatever the attempts").isEqualTo(1);
    }

    // ------------------------------------------------------------------ fixtures

    private static UUID hold(Trajet t, int seats) {
        UUID reservation = UUID.randomUUID();
        blocages.bloquerPlaces(t.getId(), ConcurrencyEnv.req(reservation, seats));
        return reservation;
    }

    private static void assertState(Trajet t, int seats, String statut) {
        assertThat(env.seats(t.getId())).as("available seats").isEqualTo(seats);
        assertThat(env.statut(t.getId())).isEqualTo(statut);
    }

    private static int ledgerRows() {
        return env.verify.queryForObject("select count(*) from evenement_traite", Integer.class);
    }

    // ------------------------------------------------------------------ 1. valid confirmation

    @Test
    void validConfirmation_confirmsTheHold_keepsSeats_andRecordsTheEvent() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        UUID eventId = UUID.randomUUID();
        String json = confirmed(eventId, r, t.getId());

        deliverOk(CONFIRMED, json);

        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
        assertState(t, 1, "PUBLIE");
        Map<String, Object> row = env.verify.queryForMap(
                "select type, reservation_id from evenement_traite where event_id = ?", eventId.toString());
        assertThat(row.get("type")).isEqualTo("ReservationConfirmed");
        assertThat(row.get("reservation_id")).isEqualTo(r.toString());
        assertThat(dlqDepth()).isZero();
        ConcurrencyEnv.record("1. valid ReservationConfirmed", "1x",
                "ACTIF -> CONFIRME, seats unchanged, 1 ledger row, 1 attempt, acked, DLQ empty");
        ConcurrencyEnv.record("[payload] ReservationConfirmed accepted", "-", json);
    }

    // ------------------------------------------------------------------ 2. valid cancellation

    @Test
    void validCancellation_releasesActiveAndConfirmedHolds_restoringSeatsOnce() {
        Trajet t = env.trajet(3);
        UUID active = hold(t, 2);
        UUID confirmed = hold(t, 1);
        deliverOk(CONFIRMED, confirmed(UUID.randomUUID(), confirmed, t.getId()));
        assertState(t, 0, "COMPLET");

        String first = cancelled(UUID.randomUUID(), active, t.getId(), 2);
        deliverOk(CANCELLED, first);
        assertThat(env.holdStatut(active)).isEqualTo("LIBERE");
        assertState(t, 2, "PUBLIE"); // COMPLET reopened

        deliverOk(CANCELLED, cancelled(UUID.randomUUID(), confirmed, t.getId(), 1));
        assertThat(env.holdStatut(confirmed)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");
        assertThat(env.committedSeats(t.getId())).isZero();
        assertThat(env.ledgerForReservation(active)).isEqualTo(1);
        assertThat(env.ledgerForReservation(confirmed)).isEqualTo(2);
        assertThat(dlqDepth()).isZero();
        ConcurrencyEnv.record("2. valid ReservationCancelled (ACTIF and CONFIRME)", "1x",
                "both LIBERE, seats 0 -> 2 -> 3, COMPLET reopened, one attempt each, DLQ empty");
        ConcurrencyEnv.record("[payload] ReservationCancelled accepted", "-", first);
    }

    // ------------------------------------------------------------------ 3. duplicates

    @Test
    void sequentialDuplicates_haveOneEffect_oneLedgerRow_andAreAcknowledged() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        UUID confirmId = UUID.randomUUID();
        String confirm = confirmed(confirmId, r, t.getId());
        for (int i = 0; i < 3; i++) {
            deliverOk(CONFIRMED, confirm);
        }
        assertThat(env.ledger(confirmId)).isEqualTo(1);
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");

        UUID cancelId = UUID.randomUUID();
        String cancel = cancelled(cancelId, r, t.getId(), 2);
        for (int i = 0; i < 3; i++) {
            deliverOk(CANCELLED, cancel);
        }
        assertThat(env.ledger(cancelId)).isEqualTo(1);
        assertState(t, 3, "PUBLIE");
        assertThat(dlqDepth()).isZero();
        ConcurrencyEnv.record("3a. sequential duplicates (3x confirm, 3x cancel)", "6 msgs",
                "one ledger row per eventId, seats restored once, each acked on its first attempt, DLQ empty");
    }

    @Test
    void concurrentDuplicates_onTwoInstances_areResolvedByTheUniqueLedgerKey_andAcknowledged() throws Exception {
        ConfigurableApplicationContext second = StartupSupport.start(env.database, appArgs());
        Logger listenerLog = (Logger) LoggerFactory.getLogger(ReservationEventListener.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        listenerLog.addAppender(captured);
        try {
            startConsumers(second);
            await("two consumers", () -> rabbit.queueState(QUEUE).consumers() == 2);

            for (String routingKey : List.of(CONFIRMED, CANCELLED)) {
                Trajet t = env.trajet(3);
                UUID r = hold(t, 2);
                UUID eventId = UUID.randomUUID();
                String json = routingKey.equals(CONFIRMED) ? confirmed(eventId, r, t.getId())
                        : cancelled(eventId, r, t.getId(), 2);
                ListenerProbe.reset();
                captured.list.clear();
                List<String> ids = new ArrayList<>();
                try (RowLockHolder holder = new RowLockHolder(env, t.getId())) {
                    for (int i = 0; i < 6; i++) {
                        ids.add(publish(routingKey, json));
                    }
                    // both consumers passed the "already processed?" check and now wait for the trip row
                    assertThat(env.awaitLockWaiters(2, 4)).as("two deliveries of one event in flight").isTrue();
                }
                await("six attempts", () -> ListenerProbe.attempts().size() >= 6);
                awaitDrained();

                List<Attempt> attempts = ListenerProbe.attempts();
                assertThat(attempts).as("one attempt per delivery: nothing retried").hasSize(6)
                        .allSatisfy(a -> assertThat(a.failure()).isNull());
                assertThat(attempts).extracting(Attempt::messageId).containsExactlyInAnyOrderElementsOf(ids);
                assertThat(attempts).extracting(Attempt::consumerTag).as("both instances consumed")
                        .containsOnly(attempts.get(0).consumerTag(), attempts.stream().map(Attempt::consumerTag)
                                .filter(tag -> !tag.equals(attempts.get(0).consumerTag())).findFirst().orElseThrow());
                assertThat(captured.list).extracting(ILoggingEvent::getFormattedMessage)
                        .filteredOn(m -> m.contains("deja traite par une livraison concurrente"))
                        .as("the losing concurrent delivery hit the unique key and was acknowledged as duplicate")
                        .hasSize(1);
                assertThat(env.ledger(eventId)).isEqualTo(1);
                assertThat(env.ledgerForReservation(r)).isEqualTo(1);
                if (routingKey.equals(CONFIRMED)) {
                    assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
                    assertState(t, 1, "PUBLIE");
                } else {
                    assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
                    assertState(t, 3, "PUBLIE");
                }
                assertThat(dlqDepth()).isZero();
                ConcurrencyEnv.record("3b. concurrent duplicates, 2 instances, " + routingKey, "6 msgs",
                        "2 in flight on the same row: 1 applied, 1 DataIntegrityViolation caught -> acked, 4 DOUBLON; "
                                + "6 attempts, 0 retries, 1 ledger row, DLQ empty");
            }
        } finally {
            listenerLog.detachAppender(captured);
            second.close();
        }
    }

    // ------------------------------------------------------------------ 4. repeated business operations

    @Test
    void differentEventIdsForTheSameOperation_areIdempotent() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        deliverOk(CONFIRMED, confirmed(UUID.randomUUID(), r, t.getId()));
        deliverOk(CONFIRMED, confirmed(UUID.randomUUID(), r, t.getId()));
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
        assertState(t, 1, "PUBLIE");

        deliverOk(CANCELLED, cancelled(UUID.randomUUID(), r, t.getId(), 2));
        deliverOk(CANCELLED, cancelled(UUID.randomUUID(), r, t.getId(), 2));
        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");
        assertThat(env.ledgerForReservation(r)).as("every distinct event is recorded").isEqualTo(4);
        assertThat(dlqDepth()).isZero();

        // cancel before confirm (out of order): the late confirmation is refused, never re-takes the seats
        String late = confirmed(UUID.randomUUID(), r, t.getId());
        deliverOk(CONFIRMED, late);
        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");
        assertSeatRejected(r);

        // current behaviour, relies on the producer: an eventId reused across event types is treated as a duplicate
        Trajet other = env.trajet(3);
        UUID r2 = hold(other, 1);
        UUID reused = UUID.randomUUID();
        deliverOk(CONFIRMED, confirmed(reused, r2, other.getId()));
        deliverOk(CANCELLED, cancelled(reused, r2, other.getId(), 1));
        assertThat(env.holdStatut(r2)).as("cancellation silently ignored").isEqualTo("CONFIRME");
        assertState(other, 2, "PUBLIE");
        ConcurrencyEnv.record("4. distinct eventIds, repeated operations", "1x",
                "2nd confirm DEJA_CONFIRME, 2nd cancel ignored (seats once), confirm after cancel -> seat.rejected; "
                        + "NOTE: an eventId reused by another event type is acked as DOUBLON and has no effect");
    }

    // ------------------------------------------------------------------ 5. late confirmation

    @Test
    void lateConfirmationOfAnExpiredHold_isAnsweredBySeatRejected_andSeatsAreRestoredExactlyOnce() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        // (a) due but not yet reaped: the delivery itself expires the hold, once
        TestClock.set(base);
        Trajet due = env.trajet(3);
        UUID r1 = hold(due, 2);
        TestClock.set(base.plus(16, ChronoUnit.MINUTES));
        String json1 = confirmed(UUID.randomUUID(), r1, due.getId());
        deliverOk(CONFIRMED, json1);
        assertThat(env.holdStatut(r1)).isEqualTo("EXPIRE");
        assertState(due, 3, "PUBLIE");
        assertSeatRejected(r1);

        // (b) already reaped by the expiration run before the confirmation arrives
        TestClock.set(base);
        Trajet reaped = env.trajet(3);
        UUID r2 = hold(reaped, 2);
        TestClock.set(base.plus(16, ChronoUnit.MINUTES));
        assertThat(env.bean(BlocageExpirationService.class).expirerPourTrajet(reaped.getId())).isEqualTo(1);
        String json2 = confirmed(UUID.randomUUID(), r2, reaped.getId());
        deliverOk(CONFIRMED, json2);
        assertThat(env.holdStatut(r2)).isEqualTo("EXPIRE");
        assertState(reaped, 3, "PUBLIE");
        assertSeatRejected(r2);
        ConcurrencyEnv.record("5. late confirmation (due, and already reaped)", "2x",
                "1 attempt each, acked; hold EXPIRE, seats restored exactly once, one seat.rejected event each");
    }

    /** The refusal is recorded with exactly one event for Booking, in the same transaction. */
    private static void assertSeatRejected(UUID reservationId) {
        assertThat(env.verify.queryForObject("select count(*) from outbox_event where routing_key = 'seat.rejected' "
                + "and aggregate_id = ?", Integer.class, reservationId.toString())).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 6. cancelled / completed trip

    @Test
    void confirmationOnACancelledOrCompletedTrip_isDeadLettered_withoutChangingTheHold() {
        for (String end : List.of("ANNULE", "TERMINE")) {
            Trajet t = env.trajet(3);
            UUID r = hold(t, 2);
            if (end.equals("ANNULE")) {
                env.bean(ITrajetService.class).annulerTrajet(t.getId(), t.getConducteurId());
            } else {
                // no production operation completes a trip yet: fixture written directly
                env.verify.update("update trajet set statut = 'TERMINE' where id = ?", t.getId().toString());
            }
            String json = confirmed(UUID.randomUUID(), r, t.getId());

            deliverDead(CONFIRMED, json, end);

            assertThat(env.holdStatut(r)).as("hold untouched").isEqualTo("ACTIF");
            assertState(t, 1, end);
            assertThat(env.ledgerForReservation(r)).isZero();
            assertDeadLetter(takeDeadLetter(), CONFIRMED, json);
        }
        ConcurrencyEnv.record("6. confirmation after trip ANNULE / TERMINE", "2x",
                "3 attempts then DLQ; hold stays ACTIF, seats and trip status unchanged, no ledger row");
    }

    // ------------------------------------------------------------------ 7. unknown / mismatched / wrong quantity

    @Test
    void unknownReservationsMismatchedTripsAndWrongQuantities_areDeadLettered_withoutAnyChange() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        Trajet other = env.trajet(3);
        int ledger = ledgerRows();
        record Case(String routingKey, String json, String reason) {
        }
        List<Case> cases = List.of(
                new Case(CONFIRMED, confirmed(UUID.randomUUID(), UUID.randomUUID(), t.getId()), "Reservation inconnue"),
                new Case(CANCELLED, cancelled(UUID.randomUUID(), UUID.randomUUID(), t.getId(), 1),
                        "Reservation inconnue"),
                new Case(CONFIRMED, confirmed(UUID.randomUUID(), r, UUID.randomUUID()), "Trajet inconnu"),
                new Case(CONFIRMED, confirmed(UUID.randomUUID(), r, other.getId()), "n'appartient pas au trajet"),
                new Case(CANCELLED, cancelled(UUID.randomUUID(), r, other.getId(), 2), "n'appartient pas au trajet"),
                new Case(CANCELLED, cancelled(UUID.randomUUID(), r, t.getId(), 1), "nombrePlaces different"),
                new Case(CANCELLED, cancelled(UUID.randomUUID(), r, t.getId(), 3), "nombrePlaces different"));
        for (Case c : cases) {
            deliverDead(c.routingKey(), c.json(), c.reason());
            assertDeadLetter(takeDeadLetter(), c.routingKey(), c.json());
        }
        assertThat(env.holdStatut(r)).isEqualTo("ACTIF");
        assertState(t, 1, "PUBLIE");
        assertState(other, 3, "PUBLIE");
        assertThat(ledgerRows()).isEqualTo(ledger);
        ConcurrencyEnv.record("7. unknown reservation / trip, wrong trip, wrong quantity", "7 msgs",
                "each 3 attempts then DLQ with original payload; no state change, no ledger row");
    }

    // ------------------------------------------------------------------ 8. malformed / incomplete

    @Test
    void malformedAndIncompleteMessages_areDeadLettered_andTheConsumerCarriesOn() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        int ledger = ledgerRows();
        UUID e = UUID.randomUUID();
        String trip = t.getId().toString();
        record Bad(String routingKey, String json, String contentType) {
        }
        String json = MessageProperties.CONTENT_TYPE_JSON;
        String ids = "\"reservationId\":\"" + r + "\",\"tripId\":\"" + trip + "\"";
        List<Bad> bad = List.of(
                new Bad(CONFIRMED, "not json", json),
                new Bad(CONFIRMED, "", json),
                new Bad(CONFIRMED, "{\"eventId\":\"" + e + "\",", json),
                new Bad(CONFIRMED, "not json either", MessageProperties.CONTENT_TYPE_TEXT_PLAIN),
                new Bad(CONFIRMED, "null", json),
                new Bad(CONFIRMED, "{" + ids + "}", json),
                new Bad(CONFIRMED, "{\"eventId\":\"" + e + "\",\"tripId\":\"" + trip + "\"}", json),
                new Bad(CONFIRMED, "{\"eventId\":\"" + e + "\",\"reservationId\":\"" + r + "\"}", json),
                new Bad(CONFIRMED, "{\"eventId\":\"not-a-uuid\"," + ids + "}", json),
                new Bad(CANCELLED, "{\"eventId\":\"" + e + "\"," + ids + "}", json),
                new Bad(CANCELLED, "{\"eventId\":\"" + e + "\"," + ids + ",\"nombrePlaces\":-2}", json));
        List<String> published = bad.stream()
                .map(b -> publish(b.routingKey(), b.json(), b.contentType(), null)).toList();
        String good = publish(CONFIRMED, confirmed(UUID.randomUUID(), r, t.getId())); // queued behind all of them

        await("all poison messages dead-lettered", () -> dlqDepth() == bad.size());
        await("the valid message behind them", () -> !ListenerProbe.attempts(good).isEmpty());
        awaitDrained();

        for (int i = 0; i < bad.size(); i++) {
            Bad b = bad.get(i);
            assertThat(ListenerProbe.failures(published.get(i))).as("failed attempts for '" + b.json() + "'").hasSize(3);
            assertThat(ListenerProbe.attempts(published.get(i))).as("listener calls for '" + b.json() + "'")
                    .hasSize(3);
            assertDeadLetter(takeDeadLetter(), b.routingKey(), b.json()); // dead-lettered in publication order
        }
        assertThat(ListenerProbe.attempts(good)).hasSize(1).allSatisfy(a -> assertThat(a.failure()).isNull());
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
        assertState(t, 1, "PUBLIE");
        assertThat(ledgerRows()).as("only the valid event").isEqualTo(ledger + 1);
        ConcurrencyEnv.record("8. malformed JSON / missing fields", bad.size() + " msgs",
                "each 3 listener attempts then DLQ, byte-identical payload; the valid message behind them processed "
                        + "afterwards");
    }

    @Test
    void optionalAndUnknownFields_areTolerated() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        String confirm = "{\"eventId\":\"" + UUID.randomUUID() + "\",\"reservationId\":\"" + r + "\",\"tripId\":\""
                + t.getId() + "\",\"unexpected\":{\"a\":1}}";
        deliverOk(CONFIRMED, confirm);
        String cancel = "{\"eventId\":\"" + UUID.randomUUID() + "\",\"reservationId\":\"" + r + "\",\"tripId\":\""
                + t.getId() + "\",\"nombrePlaces\":2}";
        deliverOk(CANCELLED, cancel);
        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");
        ConcurrencyEnv.record("8b. minimal payloads, unknown field", "2 msgs",
                "accepted without occurredAt / motif and with an unknown field");
    }

    // ------------------------------------------------------------------ proposed Booking payloads (extra fields)

    /** The same JSON object with more members appended. */
    private static String with(String json, String members) {
        return json.substring(0, json.length() - 1) + "," + members + "}";
    }

    private static String userId() {
        return "\"userId\":\"" + UUID.randomUUID() + "\"";
    }

    private static String recipients() {
        return "\"recipients\":[\"" + UUID.randomUUID() + "\",\"" + UUID.randomUUID() + "\"]";
    }

    @Test
    void bookingPayloads_withNotificationFields_areApplied_andDuplicatesHaveNoSecondEffect() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        UUID confirmId = UUID.randomUUID();
        UUID cancelId = UUID.randomUUID();
        String confirm = with(confirmed(confirmId, r, t.getId()), userId());
        String cancel = with(cancelled(cancelId, r, t.getId(), 2), userId() + "," + recipients());

        deliverOk(CONFIRMED, confirm);
        deliverOk(CONFIRMED, confirm);
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
        assertState(t, 1, "PUBLIE");

        deliverOk(CANCELLED, cancel);
        deliverOk(CANCELLED, cancel);
        deliverOk(CONFIRMED, confirm); // redelivered after the cancellation: still just a duplicate
        // same event, different notification fields: the eventId alone identifies it
        deliverOk(CANCELLED, with(cancelled(cancelId, r, t.getId(), 2), userId() + ",\"recipients\":[]"));

        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");
        assertThat(env.ledger(confirmId)).isEqualTo(1);
        assertThat(env.ledger(cancelId)).isEqualTo(1);
        assertThat(env.ledgerForReservation(r)).isEqualTo(2);
        assertThat(dlqDepth()).isZero();
        ConcurrencyEnv.record("B1. Booking payloads, confirm then cancel, with duplicates", "6 msgs",
                "one ledger row per eventId, seats restored once, one attempt each, DLQ empty");
        ConcurrencyEnv.record("[payload] Booking ReservationConfirmed accepted", "-", confirm);
        ConcurrencyEnv.record("[payload] Booking ReservationCancelled accepted", "-", cancel);
    }

    /** Carpooling does not read the notification fields, so it cannot vouch for them: Communication has to. */
    @Test
    void bookingNotificationFields_areNotValidatedByCarpooling() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        deliverOk(CONFIRMED, with(confirmed(UUID.randomUUID(), r, t.getId()), "\"userId\":\"not-a-uuid\""));
        deliverOk(CANCELLED, with(cancelled(UUID.randomUUID(), r, t.getId(), 2),
                "\"userId\":null,\"recipients\":\"not-an-array\""));
        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");
        assertThat(dlqDepth()).isZero();
        ConcurrencyEnv.record("B2. malformed userId / recipients", "2 msgs", "ignored; business effect applied");
    }

    @Test
    void bookingPayloads_withInvalidBusinessFields_areStillDeadLettered() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        int ledger = ledgerRows();
        String confirm = with(confirmed(UUID.randomUUID(), r, t.getId()), userId());
        String cancel = with(cancelled(UUID.randomUUID(), r, t.getId(), 2), userId() + "," + recipients());

        record Case(String routingKey, String json) {
        }
        List<Case> cases = new ArrayList<>();
        for (var valid : List.of(new Case(CONFIRMED, confirm), new Case(CANCELLED, cancel))) {
            for (String field : List.of("eventId", "reservationId", "tripId")) {
                cases.add(new Case(valid.routingKey(), valid.json().replace("\"" + field + "\":", "\"x" + field + "\":")));
            }
        }
        cases.add(new Case(CONFIRMED, confirm.replace("\"tripId\":", "\"trajetId\":")));
        cases.add(new Case(CANCELLED, cancel.replace("\"nombrePlaces\":2,", "")));
        for (String seats : List.of("null", "0", "-2", "1", "\"two\"")) {
            cases.add(new Case(CANCELLED, cancel.replace("\"nombrePlaces\":2", "\"nombrePlaces\":" + seats)));
        }
        for (Case c : cases) {
            assertThat(c.json()).as("the case really differs").isNotIn(confirm, cancel);
            deliverDead(c.routingKey(), c.json(), null);
            assertDeadLetter(takeDeadLetter(), c.routingKey(), c.json());
        }
        assertThat(env.holdStatut(r)).isEqualTo("ACTIF");
        assertState(t, 1, "PUBLIE");
        assertThat(ledgerRows()).isEqualTo(ledger);
        ConcurrencyEnv.record("B3. invalid business fields in Booking payloads", cases.size() + " msgs",
                "3 attempts then DLQ, original payload; no state change");
    }

    @Test
    void cancellationSeatCount_mustBeAPositiveJsonInteger() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        int ledger = ledgerRows();
        String valid = cancelled(UUID.randomUUID(), r, t.getId(), 2);
        List<String> bad = new ArrayList<>();
        for (String value : List.of("2.9", "2.0", "\"2\"", "-2", "0", "null", "true", "false", "2147483648",
                "4294967298")) {
            bad.add(valid.replace("\"nombrePlaces\":2", "\"nombrePlaces\":" + value));
        }
        bad.add(valid.replace("\"nombrePlaces\":2,", ""));
        for (String json : bad) {
            assertThat(json).isNotEqualTo(valid);
            deliverDead(CANCELLED, json, "nombrePlaces must be a positive JSON integer");
            assertDeadLetter(takeDeadLetter(), CANCELLED, json);
            assertThat(env.holdStatut(r)).as(json).isEqualTo("ACTIF");
            assertState(t, 1, "PUBLIE");
            assertThat(ledgerRows()).as(json).isEqualTo(ledger);
        }

        deliverOk(CANCELLED, valid); // the same eventId was never recorded
        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");
        Trajet one = env.trajet(3);
        UUID r1 = hold(one, 1);
        deliverOk(CANCELLED, cancelled(UUID.randomUUID(), r1, one.getId(), 1));
        assertState(one, 3, "PUBLIE");
        ConcurrencyEnv.record("B4. non-integer / non-positive / missing nombrePlaces", bad.size() + " msgs",
                "3 attempts then DLQ, no change to hold, seats or ledger; 1 and 2 applied");
    }

    // ------------------------------------------------------------------ type headers (interoperability)

    private static final String FOREIGN = "tn.esprit.campride.booking.event."; // no such classes on this classpath

    /** Delivered once, applied, acknowledged: no failed attempt and nothing dead-lettered. */
    private static void awaitAppliedFirstTime(String messageId) {
        await("processing", () -> !ListenerProbe.attempts(messageId).isEmpty());
        awaitDrained();
        assertThat(ListenerProbe.attempts(messageId)).hasSize(1).allSatisfy(a -> assertThat(a.failure()).isNull());
        assertThat(ListenerProbe.failures(messageId)).isEmpty();
        assertThat(dlqDepth()).isZero();
    }

    @Test
    void foreignTypeHeaders_areIgnored_forBothEvents() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        // hand-set header, then the same from an ordinary Spring producer (its converter adds the header itself)
        awaitAppliedFirstTime(publish(CONFIRMED, confirmed(UUID.randomUUID(), r, t.getId()),
                MessageProperties.CONTENT_TYPE_JSON, FOREIGN + "ReservationConfirmedEvent"));
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
        awaitAppliedFirstTime(publish(CANCELLED, cancelled(UUID.randomUUID(), r, t.getId(), 2),
                MessageProperties.CONTENT_TYPE_JSON, FOREIGN + "ReservationCancelledEvent"));
        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");

        Trajet second = env.trajet(3);
        UUID r2 = hold(second, 2);
        awaitAppliedFirstTime(springProducerSends(CONFIRMED,
                new BookingReservationConfirmed(UUID.randomUUID(), Instant.now(), r2, second.getId()),
                FOREIGN + "ReservationConfirmedEvent"));
        assertThat(env.holdStatut(r2)).isEqualTo("CONFIRME");
        awaitAppliedFirstTime(springProducerSends(CANCELLED,
                new BookingReservationCancelled(UUID.randomUUID(), Instant.now(), r2, second.getId(), 2, "spring"),
                FOREIGN + "ReservationCancelledEvent"));
        assertThat(env.holdStatut(r2)).isEqualTo("LIBERE");
        assertState(second, 3, "PUBLIE");
        ConcurrencyEnv.record("I1. foreign __TypeId__ (hand-set and Spring producer)", "4 msgs",
                "applied on the first attempt, no DLQ");
    }

    @Test
    void conflictingTypeHeaders_neverOverrideTheRoutingKey() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        // a confirmation claiming to be this service's own cancellation DTO, and the reverse
        awaitAppliedFirstTime(publish(CONFIRMED, confirmed(UUID.randomUUID(), r, t.getId()),
                MessageProperties.CONTENT_TYPE_JSON, ReservationCancelledEvent.class.getName()));
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
        awaitAppliedFirstTime(publish(CANCELLED, cancelled(UUID.randomUUID(), r, t.getId(), 2),
                MessageProperties.CONTENT_TYPE_JSON, ReservationConfirmedEvent.class.getName()));
        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");

        // a container type without its companion headers, nonsense, and a wrong content type
        Trajet other = env.trajet(3);
        UUID r2 = hold(other, 2);
        awaitAppliedFirstTime(publish(CONFIRMED, confirmed(UUID.randomUUID(), r2, other.getId()),
                MessageProperties.CONTENT_TYPE_JSON, "java.util.LinkedHashMap"));
        awaitAppliedFirstTime(publish(CONFIRMED, confirmed(UUID.randomUUID(), r2, other.getId()),
                MessageProperties.CONTENT_TYPE_TEXT_PLAIN, "%%% not a class name"));
        awaitAppliedFirstTime(publish(CANCELLED, cancelled(UUID.randomUUID(), r2, other.getId(), 2),
                "application/x-java-serialized-object", "int"));
        assertThat(env.holdStatut(r2)).isEqualTo("LIBERE");
        assertState(other, 3, "PUBLIE");
        ConcurrencyEnv.record("I2. conflicting / nonsense type headers and content types", "5 msgs",
                "routing key decides the DTO; applied on the first attempt, no DLQ");
    }

    /** Would be instantiated (JSON) or deserialized (Java serialization) if a message could choose the class. */
    public static class Canary implements java.io.Serializable {
        static final AtomicInteger CONSTRUCTED = new AtomicInteger();
        static final AtomicInteger DESERIALIZED = new AtomicInteger();

        public Canary() {
            CONSTRUCTED.incrementAndGet();
        }

        private void readObject(java.io.ObjectInputStream in) throws java.io.IOException, ClassNotFoundException {
            DESERIALIZED.incrementAndGet();
            in.defaultReadObject();
        }
    }

    @Test
    void noClassNamedByAMessage_isEverInstantiatedOrDeserialized() throws Exception {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        var serialized = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.ObjectOutputStream(serialized)) {
            out.writeObject(new Canary());
        }
        Canary.CONSTRUCTED.set(0);
        Canary.DESERIALIZED.set(0);

        awaitAppliedFirstTime(publish(CONFIRMED, confirmed(UUID.randomUUID(), r, t.getId()),
                MessageProperties.CONTENT_TYPE_JSON, Canary.class.getName()));
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");

        // a Java-serialized object is just unreadable bytes: rejected and dead-lettered unchanged
        String id = publish(ReservationMessagingConfig.EXCHANGE, CANCELLED, serialized.toByteArray(),
                "application/x-java-serialized-object", null);
        await("dead-lettering", () -> dlqDepth() == 1);
        awaitDrained();
        assertThat(ListenerProbe.failures(id)).hasSize(3);
        assertThat(takeDeadLetter().getBody()).isEqualTo(serialized.toByteArray());

        assertThat(Canary.CONSTRUCTED).as("constructor runs").hasValue(0);
        assertThat(Canary.DESERIALIZED).as("Java deserializations").hasValue(0);
        ConcurrencyEnv.record("I3. class named in a header / Java-serialized body", "2 msgs",
                "canary class never constructed nor deserialized; serialized body -> 3 attempts, DLQ");
    }

    @Test
    void invalidPayloads_withTypeHeaders_areStillRetriedAndDeadLettered() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        int ledger = ledgerRows();
        record Case(String routingKey, String json, String typeId) {
        }
        List<Case> cases = List.of(
                new Case(CONFIRMED, "not json", FOREIGN + "ReservationConfirmedEvent"),
                new Case(CONFIRMED, "{\"eventId\":\"" + UUID.randomUUID() + "\"}",
                        ReservationConfirmedEvent.class.getName()),
                new Case(CANCELLED, cancelled(UUID.randomUUID(), r, t.getId(), 0), "java.util.LinkedHashMap"),
                new Case(CANCELLED, "[]", FOREIGN + "ReservationCancelledEvent"));
        for (Case c : cases) {
            int before = dlqDepth();
            String id = publish(c.routingKey(), c.json(), MessageProperties.CONTENT_TYPE_JSON, c.typeId());
            await("dead-lettering of " + c.json(), () -> dlqDepth() == before + 1);
            awaitDrained();
            assertThat(ListenerProbe.attempts(id)).as(c.json()).hasSize(3);
            assertThat(ListenerProbe.failures(id)).as(c.json()).hasSize(3);
            assertDeadLetter(takeDeadLetter(), c.routingKey(), c.json());
        }
        assertThat(env.holdStatut(r)).isEqualTo("ACTIF");
        assertState(t, 1, "PUBLIE");
        assertThat(ledgerRows()).isEqualTo(ledger);
        ConcurrencyEnv.record("I4. malformed / invalid payloads with type headers", cases.size() + " msgs",
                "3 attempts then DLQ, original payload; no state change");
    }

    @Test
    void anUnsupportedRoutingKey_isRejected_evenWithAValidBody() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        String json = confirmed(UUID.randomUUID(), r, t.getId());
        // the only way past the two bindings: straight to the queue through the default exchange
        String id = publish("", QUEUE, json.getBytes(StandardCharsets.UTF_8), MessageProperties.CONTENT_TYPE_JSON,
                ReservationConfirmedEvent.class.getName());
        await("dead-lettering", () -> dlqDepth() == 1);
        awaitDrained();
        assertThat(ListenerProbe.attempts(id)).hasSize(3).allSatisfy(
                a -> assertThat(a.failure()).hasMessageContaining("Routing key inattendue"));
        Message dead = takeDeadLetter();
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).isEqualTo(json);
        assertThat(String.valueOf(dead.getMessageProperties().getXDeathHeader().get(0).get("routing-keys")))
                .isEqualTo("[" + QUEUE + "]");
        assertThat(env.holdStatut(r)).isEqualTo("ACTIF");
        assertThat(env.ledgerForReservation(r)).isZero();
        ConcurrencyEnv.record("I5. unsupported routing key, valid body", "1x",
                "3 attempts then DLQ, nothing applied");
    }

    /** Stand in for another service's event classes: same fields, sent through Spring's own JSON converter. */
    record BookingReservationConfirmed(UUID eventId, Instant occurredAt, UUID reservationId, UUID tripId) {
    }

    record BookingReservationCancelled(UUID eventId, Instant occurredAt, UUID reservationId, UUID tripId,
                                       int nombrePlaces, String motif) {
    }

    private static String springProducerSends(String routingKey, Object event, String typeId) {
        DefaultJackson2JavaTypeMapper typeMapper = new DefaultJackson2JavaTypeMapper();
        typeMapper.setIdClassMapping(Map.of(typeId, event.getClass()));
        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(env.bean(ObjectMapper.class));
        converter.setJavaTypeMapper(typeMapper);
        RabbitTemplate producer = new RabbitTemplate(rabbit.client.getConnectionFactory());
        producer.setMessageConverter(converter);
        String messageId = UUID.randomUUID().toString();
        producer.convertAndSend(ReservationMessagingConfig.EXCHANGE, routingKey, event, m -> {
            assertThat(String.valueOf(m.getMessageProperties().getHeaders().get("__TypeId__"))).isEqualTo(typeId);
            m.getMessageProperties().setMessageId(messageId);
            return m;
        });
        return messageId;
    }

    // ------------------------------------------------------------------ 9. transient failures

    @Test
    void transientRowLockTimeout_isRetried_andAppliedOnce() throws Exception {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        UUID eventId = UUID.randomUUID();
        CountDownLatch failed = new CountDownLatch(1);
        ListenerProbe.afterAttempt = a -> {
            if (a.failure() != null) {
                failed.countDown();
            }
        };
        String id;
        RowLockHolder holder = new RowLockHolder(env, t.getId());
        try {
            id = publish(CONFIRMED, confirmed(eventId, r, t.getId()));
            assertThat(failed.await(30, TimeUnit.SECONDS)).as("first attempt timed out on the row lock").isTrue();
            assertThat(env.holdStatut(r)).as("rolled back").isEqualTo("ACTIF");
            assertThat(env.ledger(eventId)).isZero();
        } finally {
            holder.close(); // released during the retry back-off
        }
        await("retry", () -> ListenerProbe.attempts(id).size() >= 2);
        awaitDrained();

        List<Attempt> attempts = ListenerProbe.attempts(id);
        assertThat(attempts).hasSize(2);
        assertThat(attempts.get(0).failure()).isInstanceOf(PessimisticLockingFailureException.class);
        assertThat(attempts.get(1).failure()).isNull();
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
        assertState(t, 1, "PUBLIE");
        assertThat(env.ledger(eventId)).isEqualTo(1);
        assertThat(dlqDepth()).isZero();
        ConcurrencyEnv.record("9a. real lock wait timeout, then released", "1x",
                "attempt 1 failed (lock), rolled back; attempt 2 applied it once; acked, DLQ empty");
    }

    @Test
    void failureAfterTheBusinessWrites_rollsEverythingBack_beforeTheSuccessfulRetry() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        UUID eventId = UUID.randomUUID();
        List<Object> betweenAttempts = new ArrayList<>();
        ListenerProbe.afterAttempt = a -> {
            if (a.failure() != null) { // on the consumer thread, after the rollback and before the retry
                betweenAttempts.add(env.holdStatut(r));
                betweenAttempts.add(env.seats(t.getId()));
                betweenAttempts.add(env.ledger(eventId));
            }
        };
        // the ledger insert is the last write: seats and hold have already been flushed when it fails
        FaultInjection.armLedger(eventId, new TransientDataAccessResourceException("panne transitoire (test)"));
        String id = publish(CANCELLED, cancelled(eventId, r, t.getId(), 2));
        await("retry", () -> ListenerProbe.attempts(id).size() >= 2);
        awaitDrained();

        assertThat(ListenerProbe.attempts(id)).hasSize(2);
        assertThat(betweenAttempts).as("hold, seats, ledger after the failed attempt").containsExactly("ACTIF", 1, 0);
        assertThat(env.holdStatut(r)).isEqualTo("LIBERE");
        assertState(t, 3, "PUBLIE");
        assertThat(env.ledger(eventId)).isEqualTo(1);
        assertThat(dlqDepth()).isZero();
        ConcurrencyEnv.record("9b. failure after business writes (injected)", "1x",
                "rollback verified between attempts (ACTIF, seats 1, no ledger); attempt 2 released seats once");
    }

    // ------------------------------------------------------------------ 10. persistent failure

    @Test
    void persistentFailure_isAttemptedThreeTimes_deadLettered_andNeverRequeued() throws Exception {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        UUID eventId = UUID.randomUUID();
        String json = confirmed(eventId, r, t.getId());
        String id;
        List<Attempt> attempts;
        try (RowLockHolder holder = new RowLockHolder(env, t.getId())) { // locked for all three attempts
            id = publish(CONFIRMED, json);
            await("dead-lettering", () -> dlqDepth() == 1);
            attempts = ListenerProbe.attempts(id);
        }
        awaitDrained();
        assertThat(attempts).hasSize(3).allSatisfy(
                a -> assertThat(a.failure()).isInstanceOf(PessimisticLockingFailureException.class));
        long firstGap = TimeUnit.NANOSECONDS.toMillis(attempts.get(1).startedNanos() - attempts.get(0).startedNanos());
        long secondGap = TimeUnit.NANOSECONDS.toMillis(attempts.get(2).startedNanos() - attempts.get(1).startedNanos());
        assertThat(firstGap).as("5 s lock wait + 1 s back-off").isBetween(5_900L, 12_000L);
        assertThat(secondGap).as("5 s lock wait + 2 s back-off").isBetween(6_900L, 13_000L);
        assertThat(env.holdStatut(r)).isEqualTo("ACTIF");
        assertState(t, 1, "PUBLIE");
        assertThat(env.ledger(eventId)).isZero();

        // no requeue loop: a sentinel queued afterwards is processed, and the dead message is never attempted again
        Trajet s = env.trajet(1);
        UUID rs = hold(s, 1);
        deliverOk(CONFIRMED, confirmed(UUID.randomUUID(), rs, s.getId()));
        assertThat(ListenerProbe.attempts(id)).hasSize(3);
        Message dead = takeDeadLetter();
        assertDeadLetter(dead, CONFIRMED, json);
        assertThat(dead.getMessageProperties().getMessageId()).isEqualTo(id);

        // nothing was recorded, so replaying the dead letter's payload once the cause is gone works
        deliverOk(CONFIRMED, new String(dead.getBody(), StandardCharsets.UTF_8));
        assertThat(env.holdStatut(r)).isEqualTo("CONFIRME");
        assertThat(env.ledger(eventId)).isEqualTo(1);
        ConcurrencyEnv.record("10. persistent failure (row locked throughout)", "1x",
                "3 attempts (gaps " + firstGap + " / " + secondGap + " ms incl. 5 s lock wait), x-death count 1, DLQ; "
                        + "no requeue; replay of the payload succeeds afterwards");
    }

    // ------------------------------------------------------------------ 11. consumer restart

    @Test
    void messagesPublishedWhileNoConsumerRuns_areProcessedAfterRestart() {
        for (String restart : List.of("new application instance", "listener container restart")) {
            stopConsumers(env.ctx);
            await("no consumer", () -> rabbit.queueState(QUEUE).consumers() == 0);
            Trajet t = env.trajet(3);
            UUID r1 = hold(t, 2);
            UUID r2 = hold(t, 1);
            int ledger = ledgerRows();
            ListenerProbe.reset();
            publish(CONFIRMED, confirmed(UUID.randomUUID(), r1, t.getId()));
            publish(CANCELLED, cancelled(UUID.randomUUID(), r2, t.getId(), 1));
            publish(CANCELLED, cancelled(UUID.randomUUID(), r1, t.getId(), 2));
            await("three pending", () -> rabbit.queueState(QUEUE).ready() == 3);
            assertThat(ListenerProbe.attempts()).isEmpty();
            assertState(t, 0, "COMPLET");
            assertThat(ledgerRows()).isEqualTo(ledger);

            ConfigurableApplicationContext fresh = null;
            try {
                if (restart.equals("new application instance")) {
                    fresh = StartupSupport.start(env.database, appArgs());
                    startConsumers(fresh);
                } else {
                    startConsumers(env.ctx);
                }
                await("three processed", () -> ListenerProbe.attempts().size() >= 3);
                awaitDrained();
                assertThat(ListenerProbe.attempts()).hasSize(3).allSatisfy(a -> assertThat(a.failure()).isNull());
                assertThat(env.holdStatut(r1)).isEqualTo("LIBERE");
                assertThat(env.holdStatut(r2)).isEqualTo("LIBERE");
                assertState(t, 3, "PUBLIE");
                assertThat(ledgerRows()).isEqualTo(ledger + 3);
                assertThat(dlqDepth()).isZero();
            } finally {
                if (fresh != null) {
                    fresh.close();
                }
            }
        }
        ConcurrencyEnv.record("11. consumer restart with 3 pending messages", "2x",
                "held on the broker while no consumer ran; processed in order by a new instance / a restarted "
                        + "container, one attempt each, DLQ empty");
    }

    // ------------------------------------------------------------------ 12. redelivery after commit, before ack

    @Test
    void connectionLostAfterCommitAndBeforeAck_redeliversTheMessage_withNoSecondEffect() {
        Trajet t = env.trajet(3);
        UUID r = hold(t, 2);
        UUID eventId = UUID.randomUUID();
        CountDownLatch connectionLost = new CountDownLatch(1);
        env.bean(CachingConnectionFactory.class).addConnectionListener(new ConnectionListener() {
            @Override
            public void onCreate(Connection connection) {
            }

            @Override
            public void onShutDown(com.rabbitmq.client.ShutdownSignalException signal) {
                connectionLost.countDown();
            }
        });
        List<Object> atCrash = new ArrayList<>();
        ListenerProbe.afterAttempt = a -> {
            if (atCrash.isEmpty()) {
                // the transaction has committed, the ack has not been sent: kill the connection now
                atCrash.add(env.holdStatut(r));
                atCrash.add(env.ledger(eventId));
                rabbit.closeAllConnections();
                try {
                    atCrash.add(connectionLost.await(30, TimeUnit.SECONDS));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        String id = publish(CANCELLED, cancelled(eventId, r, t.getId(), 2));
        await("redelivery", () -> ListenerProbe.attempts(id).size() >= 2);
        await("consumer back", () -> rabbit.queueState(QUEUE).consumers() == 1);
        awaitDrained();

        List<Attempt> attempts = ListenerProbe.attempts(id);
        assertThat(atCrash).as("committed before the connection was lost").containsExactly("LIBERE", 1, true);
        assertThat(attempts).hasSize(2).allSatisfy(a -> assertThat(a.failure()).isNull());
        assertThat(attempts.get(0).redelivered()).isFalse();
        assertThat(attempts.get(1).redelivered()).as("broker redelivery of the unacknowledged message").isTrue();
        assertState(t, 3, "PUBLIE");
        assertThat(env.ledger(eventId)).isEqualTo(1);
        assertThat(dlqDepth()).isZero();
        ConcurrencyEnv.record("12. connection lost after commit, before ack", "1x",
                "redelivered (redelivered=true), recognised as duplicate, acked; seats restored once; DLQ empty");
    }
}
