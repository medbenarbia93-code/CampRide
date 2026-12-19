package tn.esprit.campride.carpooling.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import tn.esprit.campride.carpooling.dto.TrajetRequestDTO;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher;
import tn.esprit.campride.carpooling.messaging.ReservationMessagingConfig;
import tn.esprit.campride.carpooling.mysql.StartupSupport.TestClock;
import tn.esprit.campride.carpooling.service.ITrajetService;
import tn.esprit.campride.carpooling.service.OutboxScheduler;
import tn.esprit.campride.carpooling.service.OutboxScheduler.Bilan;
import tn.esprit.campride.carpooling.service.OutboxService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/**
 * The outbox publisher against a REAL RabbitMQ 3.13 (disposable container) and a real, Flyway-managed MySQL 8.4.
 * Nothing is mocked: the application is started with its production configuration (application.yml, RabbitMQ
 * auto-configuration, ReservationMessagingConfig topology, publisher confirms + returns), events are produced by the
 * real trip service, and the real OutboxScheduler (constructed by hand because automatic scheduling is off) drives the
 * real OutboxMessagePublisher / RabbitTemplate. What the broker delivered is read back through a separate plain AMQP
 * client. Time is the application's Clock, driven by the test, so backoff is exact and nothing sleeps.
 */
class RabbitMqOutboxPublisherIT {

    private static final String EXCHANGE = ReservationMessagingConfig.EXCHANGE;
    private static final String RK_PUBLISHED = OutboxService.RK_RIDE_PUBLISHED;
    private static final String RK_CANCELLED = OutboxService.RK_RIDE_CANCELLED;
    private static final Duration RECEIVE = Duration.ofSeconds(15);

    private static RabbitMqSupport rabbit;
    private static ConcurrencyEnv env;
    private static OutboxScheduler scheduler;
    private static RabbitTemplate appTemplate;
    private static CachingConnectionFactory appFactory;
    private static RabbitAdmin appAdmin;
    private static ITrajetService trajets;

    @BeforeAll
    static void start() {
        rabbit = new RabbitMqSupport();
        env = new ConcurrencyEnv("--spring.rabbitmq.host=" + rabbit.host, "--spring.rabbitmq.port=" + rabbit.amqpPort);
        appTemplate = env.bean(RabbitTemplate.class);
        appFactory = env.bean(CachingConnectionFactory.class);
        appAdmin = env.bean(RabbitAdmin.class);
        trajets = env.bean(ITrajetService.class);
        scheduler = new OutboxScheduler(env.bean(OutboxService.class), env.bean(OutboxMessagePublisher.class), 50);
    }

    @AfterAll
    static void stop() {
        try {
            assertThat(env.verify.queryForObject("select count(*) from outbox_event o left join trajet t on "
                    + "t.id = o.aggregate_id where t.id is null", Integer.class))
                    .as("orphan outbox events (no trip)").isZero();
        } finally {
            try {
                env.close();
            } finally {
                try {
                    rabbit.close();
                } finally {
                    ConcurrencyEnv.writeReport("rabbitmq-outbox-report.txt");
                }
            }
        }
    }

    @BeforeEach
    void clean() {
        TestClock.reset();
        if (!rabbit.reachable()) {
            rabbit.startBroker();
        }
        env.verify.update("delete from outbox_event");
        appAdmin.initialize(); // production topology (idempotent): a previous test may have deleted or lost it
    }

    @AfterEach
    void restore() {
        TestClock.reset();
        rabbit.deleteQueues();
    }

    // ------------------------------------------------------------------ helpers

    private static Instant base() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).plusNanos(123_456_000);
    }

    private record Trip(UUID id, UUID driver) {
    }

    private TrajetRequestDTO publication(Trajet owner, UUID outing) {
        TrajetRequestDTO dto = new TrajetRequestDTO();
        dto.setSortieId(outing);
        dto.setVehiculeId(owner.getVehicule().getId());
        dto.setDepart("Sfax");
        dto.setDestination("Sousse");
        dto.setDateDepart(LocalDateTime.now().plusDays(3));
        dto.setPrixParPlace(new BigDecimal("12.50"));
        dto.setPlacesTotales(3);
        return dto;
    }

    /** Publishes a trip through the production service: stores the trip and its RidePublished event atomically. */
    private Trip publishTrip(UUID outing) {
        Trajet owner = env.trajet(2); // only used for its vehicle and driver
        UUID id = trajets.publierTrajet(owner.getConducteurId(), publication(owner, outing)).getId();
        return new Trip(id, owner.getConducteurId());
    }

    private void cancelTrip(Trip trip) {
        trajets.annulerTrajet(trip.id(), trip.driver());
    }

    record Row(long id, UUID eventId, String type, String statut, int attempts, Instant nextAttempt, String claimedBy,
               String lastError, Instant publishedAt, String payload) {
    }

    private List<Row> rows(UUID tripId) {
        return env.verify.query("select id, event_id, event_type, statut, attempts, next_attempt_at, claimed_by, "
                + "last_error, published_at, payload from outbox_event where aggregate_id = ? order by id",
                (rs, n) -> new Row(rs.getLong(1), UUID.fromString(rs.getString(2)), rs.getString(3), rs.getString(4),
                        rs.getInt(5), instant(rs.getObject(6, LocalDateTime.class)), rs.getString(7), rs.getString(8),
                        instant(rs.getObject(9, LocalDateTime.class)), rs.getString(10)), tripId.toString());
    }

    private Row only(UUID tripId) {
        List<Row> rows = rows(tripId);
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    /** DATETIME(6) holds the UTC wall time of the instant (Connector/J with serverTimezone=UTC). */
    private static Instant instant(LocalDateTime utcWallTime) {
        return utcWallTime == null ? null : utcWallTime.toInstant(ZoneOffset.UTC);
    }

    private static String body(Message m) {
        return new String(m.getBody(), StandardCharsets.UTF_8);
    }

    private static JsonNode json(String s) {
        try {
            return RabbitMqSupport.JSON.readTree(s);
        } catch (Exception e) {
            throw new AssertionError("not JSON: " + s, e);
        }
    }

    private static Set<String> fields(JsonNode n) {
        Set<String> names = new HashSet<>();
        n.fieldNames().forEachRemaining(names::add);
        return names;
    }

    // ------------------------------------------------------------------ 1. production topology

    @Test
    void productionTopology_isDeclaredOnTheBrokerWhenTheApplicationConnects() {
        // start from an empty broker as far as the production entities are concerned
        rabbit.admin.deleteExchange(EXCHANGE);
        rabbit.admin.deleteExchange(ReservationMessagingConfig.DLX);
        rabbit.admin.deleteQueue(ReservationMessagingConfig.QUEUE);
        rabbit.admin.deleteQueue(ReservationMessagingConfig.DLQ);
        rabbit.awaitManagement("/api/exchanges/%2F/" + EXCHANGE, false, 20);
        rabbit.awaitManagement("/api/queues/%2F/" + ReservationMessagingConfig.QUEUE, false, 20);

        // a brand-new application connection (no listener container is running): RabbitAdmin declares the topology
        appFactory.resetConnection();
        appTemplate.execute(channel -> null);

        JsonNode events = rabbit.awaitManagement("/api/exchanges/%2F/" + EXCHANGE, true, 20);
        assertThat(events.get("type").asText()).isEqualTo("topic");
        assertThat(events.get("durable").asBoolean()).isTrue();
        assertThat(events.get("auto_delete").asBoolean()).isFalse();
        assertThat(events.get("internal").asBoolean()).isFalse();
        JsonNode dlx = rabbit.awaitManagement("/api/exchanges/%2F/" + ReservationMessagingConfig.DLX, true, 20);
        assertThat(dlx.get("type").asText()).isEqualTo("direct");
        assertThat(dlx.get("durable").asBoolean()).isTrue();

        JsonNode queue = rabbit.awaitManagement("/api/queues/%2F/" + ReservationMessagingConfig.QUEUE, true, 20);
        assertThat(queue.get("durable").asBoolean()).isTrue();
        assertThat(queue.get("arguments").get("x-dead-letter-exchange").asText()).isEqualTo(ReservationMessagingConfig.DLX);
        assertThat(queue.get("arguments").get("x-dead-letter-routing-key").asText())
                .isEqualTo(ReservationMessagingConfig.DLQ_ROUTING_KEY);
        JsonNode dlq = rabbit.awaitManagement("/api/queues/%2F/" + ReservationMessagingConfig.DLQ, true, 20);
        assertThat(dlq.get("durable").asBoolean()).isTrue();

        Set<String> inbound = new HashSet<>();
        for (JsonNode b : rabbit.management("/api/queues/%2F/" + ReservationMessagingConfig.QUEUE + "/bindings")) {
            if (b.get("source").asText().equals(EXCHANGE)) {
                inbound.add(b.get("routing_key").asText());
            }
        }
        assertThat(inbound).containsExactlyInAnyOrder(ReservationMessagingConfig.RK_CONFIRMED,
                ReservationMessagingConfig.RK_CANCELLED);
        Set<String> dead = new HashSet<>();
        for (JsonNode b : rabbit.management("/api/queues/%2F/" + ReservationMessagingConfig.DLQ + "/bindings")) {
            if (b.get("source").asText().equals(ReservationMessagingConfig.DLX)) {
                dead.add(b.get("routing_key").asText());
            }
        }
        assertThat(dead).containsExactly(ReservationMessagingConfig.DLQ_ROUTING_KEY);
        // the producer declares no queue for its own events: consumers (Booking, Communication) bind theirs
        for (JsonNode b : rabbit.management("/api/exchanges/%2F/" + EXCHANGE + "/bindings/source")) {
            assertThat(b.get("routing_key").asText()).as("no production binding for ride.*").doesNotStartWith("ride.");
        }
        ConcurrencyEnv.record("1. production topology on a real broker", "1x",
                "campride.events topic/durable, campride.dlx direct/durable, carpooling.reservations (+DLX args) bound to "
                        + inbound + ", DLQ bound to " + dead + "; NO queue/binding for ride.published / ride.cancelled");
    }

    // ------------------------------------------------------------------ 2 / 3. routing to consumer queues

    @Test
    void ridePublished_isRoutedToTheQueueBoundToRidePublished() {
        Queue published = rabbit.consumerQueue(EXCHANGE, RK_PUBLISHED);
        Queue cancelled = rabbit.consumerQueue(EXCHANGE, RK_CANCELLED);
        TestClock.set(base());
        Trip trip = publishTrip(null);

        assertThat(scheduler.executer()).isEqualTo(new Bilan(1, 0));

        Message m = rabbit.receive(published, RECEIVE);
        assertThat(m).as("RidePublished delivered").isNotNull();
        assertThat(m.getMessageProperties().getType()).isEqualTo("RidePublished");
        assertThat(m.getMessageProperties().getReceivedRoutingKey()).isEqualTo(RK_PUBLISHED);
        assertThat(rabbit.depth(published)).as("exactly one message").isZero();
        assertThat(rabbit.depth(cancelled)).as("nothing leaks to ride.cancelled").isZero();
        assertThat(only(trip.id()).statut()).isEqualTo("ENVOYE");
        ConcurrencyEnv.record("2. RidePublished -> queue bound to ride.published", "1x",
                "delivered once to the ride.published queue, nothing in the ride.cancelled queue, row ENVOYE");
    }

    @Test
    void rideCancelled_isRoutedToTheQueueBoundToRideCancelled() {
        Queue published = rabbit.consumerQueue(EXCHANGE, RK_PUBLISHED);
        Queue cancelled = rabbit.consumerQueue(EXCHANGE, RK_CANCELLED);
        TestClock.set(base());
        Trip trip = publishTrip(null);
        cancelTrip(trip);

        assertThat(scheduler.executer()).isEqualTo(new Bilan(2, 0));

        Message c = rabbit.receive(cancelled, RECEIVE);
        assertThat(c).as("RideCancelled delivered").isNotNull();
        assertThat(c.getMessageProperties().getType()).isEqualTo("RideCancelled");
        assertThat(c.getMessageProperties().getReceivedRoutingKey()).isEqualTo(RK_CANCELLED);
        assertThat(rabbit.depth(cancelled)).isZero();
        Message p = rabbit.receive(published, RECEIVE);
        assertThat(p).isNotNull();
        assertThat(p.getMessageProperties().getType()).isEqualTo("RidePublished");
        assertThat(rabbit.depth(published)).as("the cancellation did not go to ride.published").isZero();
        assertThat(rows(trip.id())).extracting(Row::statut).containsExactly("ENVOYE", "ENVOYE");
        ConcurrencyEnv.record("3. RideCancelled -> queue bound to ride.cancelled", "1x",
                "delivered once to the ride.cancelled queue only; both rows ENVOYE");
    }

    // ------------------------------------------------------------------ 4. payloads, identifiers, properties

    @Test
    void deliveredMessages_carryTheStoredJsonIdentifiersRoutingKeysContentTypeAndPersistence() {
        Queue published = rabbit.consumerQueue(EXCHANGE, RK_PUBLISHED);
        Queue cancelled = rabbit.consumerQueue(EXCHANGE, RK_CANCELLED);
        Instant base = base();
        TestClock.set(base);
        UUID outing = UUID.randomUUID();
        Trip withOuting = publishTrip(outing);
        Trip withoutOuting = publishTrip(null);
        cancelTrip(withoutOuting);

        assertThat(scheduler.executer()).isEqualTo(new Bilan(3, 0));

        Row pubWith = only(withOuting.id());
        List<Row> pubWithout = rows(withoutOuting.id());
        Message m1 = rabbit.receive(published, RECEIVE);
        Message m2 = rabbit.receive(published, RECEIVE);
        Message m3 = rabbit.receive(cancelled, RECEIVE);
        assertThat(m1).isNotNull();
        assertThat(m2).isNotNull();
        assertThat(m3).isNotNull();
        // the per-trip order is the outbox id order; the two trips were created one after the other
        check(m1, pubWith, withOuting, "RidePublished", RK_PUBLISHED, outing, base);
        check(m2, pubWithout.get(0), withoutOuting, "RidePublished", RK_PUBLISHED, null, base);
        check(m3, pubWithout.get(1), withoutOuting, "RideCancelled", RK_CANCELLED, null, base);
        ConcurrencyEnv.record("[payload] RidePublished, with outingId", "-", body(m1));
        ConcurrencyEnv.record("[payload] RidePublished, no outingId", "-", body(m2));
        ConcurrencyEnv.record("[payload] RideCancelled, no outingId", "-", body(m3));
        assertThat(pubWith.eventId()).isNotEqualTo(pubWithout.get(0).eventId());
        ConcurrencyEnv.record("4. JSON payload, ids, routing keys, content type, persistence", "3 msgs",
                "body == stored payload byte for byte; eventId == messageId == payload.eventId; deliveryMode PERSISTENT; "
                        + "application/json, UTF-8, type header = event type, routing key as stored; optional outingId omitted");
    }

    private void check(Message m, Row stored, Trip trip, String type, String routingKey, UUID outing, Instant base) {
        MessageProperties p = m.getMessageProperties();
        assertThat(body(m)).as("body is the stored payload, unchanged").isEqualTo(stored.payload());
        assertThat(p.getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
        assertThat(p.getContentEncoding()).isEqualTo("UTF-8");
        assertThat(p.getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(p.getMessageId()).isEqualTo(stored.eventId().toString());
        assertThat(p.getType()).isEqualTo(type);
        assertThat(p.getReceivedExchange()).isEqualTo(EXCHANGE);
        assertThat(p.getReceivedRoutingKey()).isEqualTo(routingKey);
        assertThat(p.getRedelivered()).isFalse();
        JsonNode j = json(body(m));
        assertThat(fields(j)).isEqualTo(outing == null
                ? Set.of("eventId", "occurredAt", "tripId", "driverId")
                : Set.of("eventId", "occurredAt", "tripId", "outingId", "driverId"));
        assertThat(j.get("eventId").asText()).isEqualTo(stored.eventId().toString());
        assertThat(j.get("tripId").asText()).isEqualTo(trip.id().toString());
        assertThat(j.get("driverId").asText()).isEqualTo(trip.driver().toString());
        assertThat(Instant.parse(j.get("occurredAt").asText())).isEqualTo(base);
        if (outing != null) {
            assertThat(j.get("outingId").asText()).isEqualTo(outing.toString());
        }
        assertThat(stored.type()).isEqualTo(type);
    }

    // ------------------------------------------------------------------ 5. positive confirm + routing

    @Test
    void positiveConfirmationWithRouting_marksTheEventSent() {
        Queue q = rabbit.consumerQueue(EXCHANGE, RK_PUBLISHED);
        Instant base = base();
        TestClock.set(base);
        Trip trip = publishTrip(null);
        Row before = only(trip.id());
        assertThat(before.statut()).isEqualTo("EN_ATTENTE");

        assertThat(scheduler.executer()).isEqualTo(new Bilan(1, 0));

        Row after = only(trip.id());
        assertThat(after.statut()).isEqualTo("ENVOYE");
        assertThat(after.publishedAt()).isEqualTo(base);
        assertThat(after.claimedBy()).as("claim released").isNull();
        assertThat(after.lastError()).isNull();
        assertThat(after.attempts()).isEqualTo(1);
        assertThat(rabbit.depth(q)).isEqualTo(1);
        assertThat(scheduler.executer()).as("a sent event is never dispatched again").isEqualTo(new Bilan(0, 0));
        assertThat(rabbit.depth(q)).isEqualTo(1);
        ConcurrencyEnv.record("5. positive confirm + routed -> ENVOYE", "1x",
                "ENVOYE, publishedAt = clock, claim released, attempts 1; one message in the queue, never re-sent");
    }

    // ------------------------------------------------------------------ 6 / 7. mandatory, unroutable, then bound

    @Test
    void unroutableMandatoryMessage_isConfirmedByTheBrokerButReturned_andNeverMarkedSent() throws Exception {
        // a queue exists, but its binding does not match the routing key
        Queue other = rabbit.consumerQueue(EXCHANGE, RK_CANCELLED);
        Instant base = base();
        TestClock.set(base);

        // raw behaviour of the broker, through the very template the publisher uses: positive confirm AND a return
        CorrelationData probe = new CorrelationData(UUID.randomUUID().toString());
        appTemplate.send(EXCHANGE, RK_PUBLISHED, MessageBuilder.withBody("{}".getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON).build(), probe);
        CorrelationData.Confirm confirm = probe.getFuture().get(15, TimeUnit.SECONDS);
        assertThat(confirm.isAck()).as("the broker positively confirms an unroutable mandatory message").isTrue();
        assertThat(probe.getReturned()).as("and returns it, before the confirm").isNotNull();
        assertThat(probe.getReturned().getReplyCode()).isEqualTo(312);
        assertThat(probe.getReturned().getReplyText()).isEqualTo("NO_ROUTE");
        assertThat(probe.getReturned().getRoutingKey()).isEqualTo(RK_PUBLISHED);

        // the outbox publisher must therefore NOT treat the positive confirm as success
        Trip trip = publishTrip(null);
        assertThat(scheduler.executer()).isEqualTo(new Bilan(0, 1));
        Row r = only(trip.id());
        assertThat(r.statut()).isEqualTo("EN_ATTENTE");
        assertThat(r.publishedAt()).isNull();
        assertThat(r.attempts()).isEqualTo(1);
        assertThat(r.claimedBy()).as("claim released after the failure").isNull();
        assertThat(r.lastError()).contains("non routable").contains("NO_ROUTE");
        assertThat(r.nextAttempt()).isEqualTo(base.plusSeconds(5));
        assertThat(rabbit.depth(other)).as("nothing stored by the broker").isZero();
        assertThat(scheduler.executer()).as("in backoff: not retried").isEqualTo(new Bilan(0, 0));
        ConcurrencyEnv.record("6. unroutable mandatory publication", "1x",
                "broker: ack=true AND basic.return 312 NO_ROUTE (return first); outbox row stays EN_ATTENTE, attempts 1, "
                        + "backoff 5 s, last_error='" + r.lastError() + "'");
    }

    @Test
    void afterTheMissingBindingIsCreated_theRetryDeliversTheSameEventAndPayload() {
        Instant base = base();
        TestClock.set(base);
        Trip trip = publishTrip(null);
        Row original = only(trip.id());

        assertThat(scheduler.executer()).isEqualTo(new Bilan(0, 1)); // no queue at all: unroutable
        assertThat(only(trip.id()).attempts()).isEqualTo(1);

        Queue q = rabbit.consumerQueue(EXCHANGE, RK_PUBLISHED); // the consumer finally declares its queue
        TestClock.set(base.plusSeconds(5).minus(1, ChronoUnit.MICROS));
        assertThat(scheduler.executer()).as("1 microsecond early").isEqualTo(new Bilan(0, 0));
        assertThat(rabbit.depth(q)).isZero();

        TestClock.set(base.plusSeconds(5));
        assertThat(scheduler.executer()).isEqualTo(new Bilan(1, 0));

        Row sent = only(trip.id());
        assertThat(sent.statut()).isEqualTo("ENVOYE");
        assertThat(sent.attempts()).isEqualTo(2);
        assertThat(sent.eventId()).isEqualTo(original.eventId());
        assertThat(sent.payload()).isEqualTo(original.payload());
        Message m = rabbit.receive(q, RECEIVE);
        assertThat(m).isNotNull();
        assertThat(m.getMessageProperties().getMessageId()).isEqualTo(original.eventId().toString());
        assertThat(body(m)).isEqualTo(original.payload());
        assertThat(rabbit.depth(q)).as("delivered exactly once").isZero();
        ConcurrencyEnv.record("7. missing binding created, then retry", "1x",
                "unroutable first (attempt 1), not retried 1 us early, delivered at exactly +5 s on attempt 2 with the "
                        + "same eventId and byte-identical payload, ENVOYE, exactly one message");
    }

    // ------------------------------------------------------------------ 8. real broker outage and recovery

    @Test
    void brokerOutage_keepsTheEventPending_withBackoff_andDeliversAfterRecovery() {
        Instant base = base();
        TestClock.set(base);
        Trip trip = publishTrip(null);
        Row original = only(trip.id());

        // sanity: the broker works before the outage (a different event, then removed)
        Queue warm = rabbit.consumerQueue(EXCHANGE, RK_PUBLISHED);
        assertThat(scheduler.executer()).isEqualTo(new Bilan(1, 0));
        assertThat(rabbit.receive(warm, RECEIVE)).isNotNull();
        Trip pending = publishTrip(null);
        Row pendingRow = only(pending.id());

        // REAL outage: the broker process is stopped; MySQL keeps running
        rabbit.stopBroker();
        long t0 = System.nanoTime();
        assertThat(scheduler.executer()).isEqualTo(new Bilan(0, 1));
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        Row r1 = only(pending.id());
        assertThat(r1.statut()).isEqualTo("EN_ATTENTE");
        assertThat(r1.attempts()).isEqualTo(1);
        assertThat(r1.claimedBy()).isNull();
        assertThat(r1.publishedAt()).isNull();
        assertThat(r1.lastError()).contains("PublicationException");
        assertThat(r1.nextAttempt()).isEqualTo(base.plusSeconds(5));
        assertThat(millis).as("a refused connection fails fast, not after a long timeout").isLessThan(10_000);

        assertThat(scheduler.executer()).as("backoff, broker still down").isEqualTo(new Bilan(0, 0));
        TestClock.set(base.plusSeconds(5));
        assertThat(scheduler.executer()).isEqualTo(new Bilan(0, 1));
        Row r2 = only(pending.id());
        assertThat(r2.attempts()).isEqualTo(2);
        assertThat(r2.nextAttempt()).as("doubled").isEqualTo(base.plusSeconds(5).plusSeconds(10));
        assertThat(r2.statut()).isEqualTo("EN_ATTENTE");

        // recovery
        rabbit.startBroker();
        Queue q = new Queue(warm.getName(), false, false, false); // non-durable queues do not survive a restart
        rabbit.redeclare(q, EXCHANGE, RK_PUBLISHED); // the production exchange is durable and survived
        TestClock.set(base.plusSeconds(15).minus(1, ChronoUnit.MICROS));
        assertThat(scheduler.executer()).as("recovered broker, but still inside the backoff").isEqualTo(new Bilan(0, 0));
        TestClock.set(base.plusSeconds(15));
        assertThat(scheduler.executer()).isEqualTo(new Bilan(1, 0));

        Row sent = only(pending.id());
        assertThat(sent.statut()).isEqualTo("ENVOYE");
        assertThat(sent.attempts()).isEqualTo(3);
        assertThat(sent.eventId()).isEqualTo(pendingRow.eventId());
        assertThat(sent.eventId()).isNotEqualTo(original.eventId());
        Message m = rabbit.receive(q, RECEIVE);
        assertThat(m).as("delivered after the broker came back").isNotNull();
        assertThat(m.getMessageProperties().getMessageId()).isEqualTo(pendingRow.eventId().toString());
        assertThat(body(m)).isEqualTo(pendingRow.payload());
        assertThat(rabbit.depth(q)).isZero();
        ConcurrencyEnv.record("8. real broker stop / start", "1x",
                "down: failure in " + millis + " ms, row EN_ATTENTE (attempts 1 -> 2, backoff 5 s -> 10 s, last_error='"
                        + r1.lastError() + "'); after restart the application reconnected by itself, not retried inside "
                        + "the backoff, delivered at +15 s (attempt 3), same eventId and payload, once");
    }

    // ------------------------------------------------------------------ 9. order and blocking per trip

    @Test
    void rideCancelledFollowsRidePublished_inOrder_andAnUnroutablePredecessorBlocksIt() {
        // (a) normal delivery order: one queue bound to both keys sees them in publication order
        Queue both = rabbit.consumerQueue(EXCHANGE, RK_PUBLISHED, RK_CANCELLED);
        Instant base = base();
        TestClock.set(base);
        Trip first = publishTrip(null);
        cancelTrip(first);
        assertThat(scheduler.executer()).isEqualTo(new Bilan(2, 0));
        Message a = rabbit.receive(both, RECEIVE);
        Message b = rabbit.receive(both, RECEIVE);
        assertThat(a.getMessageProperties().getType()).isEqualTo("RidePublished");
        assertThat(b.getMessageProperties().getType()).isEqualTo("RideCancelled");
        assertThat(a.getMessageProperties().getMessageId()).isEqualTo(rows(first.id()).get(0).eventId().toString());
        assertThat(b.getMessageProperties().getMessageId()).isEqualTo(rows(first.id()).get(1).eventId().toString());

        // (b) ride.published has no binding, ride.cancelled has one: the predecessor is returned and blocks its successor
        rabbit.deleteQueues();
        Queue cancelledOnly = rabbit.consumerQueue(EXCHANGE, RK_CANCELLED);
        Trip second = publishTrip(null);
        cancelTrip(second);
        List<Row> two = rows(second.id());
        assertThat(scheduler.executer()).isEqualTo(new Bilan(0, 1));
        assertThat(rows(second.id())).extracting(Row::statut).containsExactly("EN_ATTENTE", "EN_ATTENTE");
        assertThat(rows(second.id())).extracting(Row::attempts).as("successor never tried").containsExactly(1, 0);
        assertThat(rabbit.depth(cancelledOnly)).as("RideCancelled must not overtake RidePublished").isZero();
        TestClock.set(base.plusSeconds(4));
        assertThat(scheduler.executer()).as("still in backoff").isEqualTo(new Bilan(0, 0));
        assertThat(rabbit.depth(cancelledOnly)).isZero();

        // the binding appears: predecessor first, successor right after, in order
        Queue publishedQ = rabbit.consumerQueue(EXCHANGE, RK_PUBLISHED);
        TestClock.set(base.plusSeconds(5));
        assertThat(scheduler.executer()).isEqualTo(new Bilan(2, 0));
        Message p = rabbit.receive(publishedQ, RECEIVE);
        Message c = rabbit.receive(cancelledOnly, RECEIVE);
        assertThat(p.getMessageProperties().getMessageId()).isEqualTo(two.get(0).eventId().toString());
        assertThat(c.getMessageProperties().getMessageId()).isEqualTo(two.get(1).eventId().toString());
        assertThat(rows(second.id())).extracting(Row::statut).containsExactly("ENVOYE", "ENVOYE");
        assertThat(rows(second.id()).get(0).publishedAt()).isEqualTo(base.plusSeconds(5));
        ConcurrencyEnv.record("9. RidePublished then RideCancelled, same trip", "2 trips",
                "normal: delivered in order. Unroutable predecessor: successor untouched (attempts 0, nothing in its "
                        + "queue) until the binding exists, then both delivered in order in one pass");
    }
}
