package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import tn.esprit.campride.carpooling.entity.OutboxEvent;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.enums.StatutOutbox;
import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher;
import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher.PublicationException;
import tn.esprit.campride.carpooling.repository.OutboxEventRepository;
import tn.esprit.campride.carpooling.service.OutboxService.MessageSortant;
import tn.esprit.campride.carpooling.service.OutboxService.Reclamation;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Claiming, ordering, backoff, abandoned claims and the scheduler loop, with a controllable clock. */
@DataJpaTest
class OutboxDispatchTest {

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2030-01-01T10:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    @Autowired OutboxEventRepository repository;

    MutableClock clock = new MutableClock();
    OutboxService service;
    OutboxMessagePublisher publisher = mock(OutboxMessagePublisher.class);
    OutboxScheduler scheduler;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        service = new OutboxService(repository, mapper, clock, Duration.ofMinutes(2), Duration.ofSeconds(10),
                Duration.ofSeconds(60));
        scheduler = new OutboxScheduler(service, publisher, 10);
    }

    private Trajet trip(UUID id) {
        Trajet t = new Trajet();
        t.setId(id);
        t.setConducteurId(UUID.randomUUID());
        return t;
    }

    private OutboxEvent publish(UUID tripId) {
        service.enregistrerRidePublished(trip(tripId));
        return repository.findAll().stream().max((a, b) -> Long.compare(a.getId(), b.getId())).orElseThrow();
    }

    private OutboxEvent reload(OutboxEvent e) {
        return repository.findById(e.getId()).orElseThrow();
    }

    private List<UUID> sentEventIds() throws Exception {
        ArgumentCaptor<MessageSortant> c = ArgumentCaptor.forClass(MessageSortant.class);
        verify(publisher, org.mockito.Mockito.atLeast(0)).publier(c.capture());
        return c.getAllValues().stream().map(MessageSortant::eventId).toList();
    }

    @Test
    void successfulRun_marksEventSentAndKeepsPayloadImmutable() throws Exception {
        OutboxEvent e = publish(UUID.randomUUID());
        String payload = e.getPayload();

        OutboxScheduler.Bilan bilan = scheduler.executer();

        assertThat(bilan).isEqualTo(new OutboxScheduler.Bilan(1, 0));
        OutboxEvent r = reload(e);
        assertThat(r.getStatut()).isEqualTo(StatutOutbox.ENVOYE);
        assertThat(r.getPublishedAt()).isNotNull();
        assertThat(r.getAttempts()).isEqualTo(1);
        assertThat(r.getPayload()).isEqualTo(payload);
        assertThat(r.getClaimedBy()).isNull();
        scheduler.executer();
        verify(publisher, times(1)).publier(any()); // a sent event is never published again
    }

    @Test
    void failedPublication_isPreservedBackedOffAndRetriedWithTheSameEventId() throws Exception {
        OutboxEvent e = publish(UUID.randomUUID());
        doThrow(new PublicationException("broker down", null)).when(publisher).publier(any());

        assertThat(scheduler.executer()).isEqualTo(new OutboxScheduler.Bilan(0, 1));
        OutboxEvent r = reload(e);
        assertThat(r.getStatut()).isEqualTo(StatutOutbox.EN_ATTENTE);
        assertThat(r.getAttempts()).isEqualTo(1);
        assertThat(r.getLastError()).contains("broker down");
        assertThat(r.getClaimedBy()).isNull();

        scheduler.executer(); // still inside the backoff window
        verify(publisher, times(1)).publier(any());

        clock.advance(Duration.ofSeconds(11));
        org.mockito.Mockito.doNothing().when(publisher).publier(any());
        assertThat(scheduler.executer()).isEqualTo(new OutboxScheduler.Bilan(1, 0));

        assertThat(reload(e).getStatut()).isEqualTo(StatutOutbox.ENVOYE);
        assertThat(reload(e).getAttempts()).isEqualTo(2);
        assertThat(sentEventIds()).containsExactly(e.getEventId(), e.getEventId());
    }

    @Test
    void backoffDoublesAndIsCapped() {
        assertThat(service.delaiAvantNouvelEssai(1)).isEqualTo(Duration.ofSeconds(10));
        assertThat(service.delaiAvantNouvelEssai(2)).isEqualTo(Duration.ofSeconds(20));
        assertThat(service.delaiAvantNouvelEssai(3)).isEqualTo(Duration.ofSeconds(40));
        assertThat(service.delaiAvantNouvelEssai(4)).isEqualTo(Duration.ofSeconds(60));
        assertThat(service.delaiAvantNouvelEssai(500)).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void unexpectedPublisherError_isTreatedAsAFailureAndDoesNotStopOtherTrips() throws Exception {
        OutboxEvent bad = publish(UUID.randomUUID());
        OutboxEvent good = publish(UUID.randomUUID());
        doThrow(new IllegalStateException("boom")).when(publisher).publier(
                org.mockito.ArgumentMatchers.argThat(m -> m.eventId().equals(bad.getEventId())));

        assertThat(scheduler.executer()).isEqualTo(new OutboxScheduler.Bilan(1, 1));

        assertThat(reload(bad).getStatut()).isEqualTo(StatutOutbox.EN_ATTENTE);
        assertThat(reload(good).getStatut()).isEqualTo(StatutOutbox.ENVOYE);
    }

    @Test
    void eventsOfOneTrip_areDeliveredInOrder_andAFailureBlocksLaterOnes() throws Exception {
        UUID trip = UUID.randomUUID();
        OutboxEvent first = publish(trip);
        service.enregistrerRideCancelled(trip(trip));
        OutboxEvent second = repository.findAll().stream().filter(o -> !o.getId().equals(first.getId()))
                .findFirst().orElseThrow();
        doThrow(new PublicationException("down", null)).when(publisher).publier(
                org.mockito.ArgumentMatchers.argThat(m -> m != null && m.eventId().equals(first.getEventId())));

        scheduler.executer();
        assertThat(reload(second).getStatut()).isEqualTo(StatutOutbox.EN_ATTENTE);
        verify(publisher, never()).publier(org.mockito.ArgumentMatchers.argThat(
                m -> m != null && m.eventId().equals(second.getEventId())));

        clock.advance(Duration.ofSeconds(11));
        org.mockito.Mockito.doNothing().when(publisher).publier(any());
        scheduler.executer(); // the head goes first; its successor becomes claimable only afterwards
        scheduler.executer();

        assertThat(sentEventIds()).containsSequence(first.getEventId(), first.getEventId(), second.getEventId());
        assertThat(reload(first).getStatut()).isEqualTo(StatutOutbox.ENVOYE);
        assertThat(reload(second).getStatut()).isEqualTo(StatutOutbox.ENVOYE);
    }

    @Test
    void differentTripsAreClaimedIndependently_sameTripOneAtATime() {
        UUID trip = UUID.randomUUID();
        publish(trip);
        service.enregistrerRideCancelled(trip(trip));
        publish(UUID.randomUUID());

        List<MessageSortant> claimed = new ArrayList<>();
        service.reclamerSuivant(10).ifPresent(r -> claimed.add(r.message()));
        service.reclamerSuivant(10).ifPresent(r -> claimed.add(r.message()));

        assertThat(service.reclamerSuivant(10)).isEmpty(); // the cancellation waits behind its trip's publication
        assertThat(claimed).hasSize(2);
        assertThat(claimed).extracting(MessageSortant::eventType).containsOnly("RidePublished");
    }

    @Test
    void claimedEvents_areNotClaimableByAnotherWorker_untilTheClaimTimesOut() {
        OutboxEvent e = publish(UUID.randomUUID());

        Reclamation w1 = service.reclamerSuivant(10).orElseThrow();
        assertThat(service.reclamerSuivant(10)).isEmpty();

        clock.advance(Duration.ofMinutes(3)); // worker w1 died holding the claim
        Reclamation w2 = service.reclamerSuivant(10).orElseThrow();
        assertThat(w2.message().eventId()).isEqualTo(e.getEventId());
        assertThat(w2.message().attempts()).isEqualTo(2);
        assertThat(w2.jeton()).isNotEqualTo(w1.jeton()); // a fresh token per claim attempt

        // the original worker finishing late can neither complete nor fail the event it lost
        assertThat(service.marquerEnvoye(e.getId(), w1.jeton())).isFalse();
        assertThat(service.marquerEchec(e.getId(), w1.jeton(), 1, "late")).isFalse();
        assertThat(reload(e).getStatut()).isEqualTo(StatutOutbox.EN_ATTENTE);
        assertThat(service.marquerEnvoye(e.getId(), w2.jeton())).isTrue();
    }

    @Test
    void eachClaimTakesExactlyOneEvent() {
        for (int i = 0; i < 5; i++) {
            publish(UUID.randomUUID());
        }

        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(service.reclamerSuivant(2).orElseThrow().message().id());
        }
        assertThat(ids).doesNotHaveDuplicates();
        assertThat(service.reclamerSuivant(2)).isEmpty();
    }

    @Test
    void claimExpiringBeforePublication_isDetected_andNeverPublishedWithTheStaleToken() throws Exception {
        OutboxEvent e = publish(UUID.randomUUID());
        OutboxService spied = org.mockito.Mockito.spy(service);
        AtomicBoolean first = new AtomicBoolean(true);
        org.mockito.Mockito.doAnswer(inv -> {
            Object claim = inv.callRealMethod();
            if (first.getAndSet(false)) {
                clock.advance(Duration.ofMinutes(3)); // the claim times out between claiming and sending
            }
            return claim;
        }).when(spied).reclamerSuivant(org.mockito.ArgumentMatchers.anyInt());
        OutboxScheduler slow = new OutboxScheduler(spied, publisher, 10);

        assertThat(slow.executer()).isEqualTo(new OutboxScheduler.Bilan(1, 0));

        verify(publisher, times(1)).publier(any()); // only the second, valid claim reached the broker
        OutboxEvent r = reload(e);
        assertThat(r.getStatut()).isEqualTo(StatutOutbox.ENVOYE);
        assertThat(r.getAttempts()).isEqualTo(2);
    }

    @Test
    void expiredWorkerResumingAfterTakeover_cannotCompleteOrFail_andLeavesTheNewOwnerIntact() {
        OutboxEvent e = publish(UUID.randomUUID());
        Reclamation a = service.reclamerSuivant(10).orElseThrow();
        clock.advance(Duration.ofMinutes(3));
        Reclamation b = service.reclamerSuivant(10).orElseThrow();

        assertThat(service.reclamationValide(e.getId(), a.jeton())).isFalse();
        assertThat(service.reclamationValide(e.getId(), b.jeton())).isTrue();
        // stale failure callback: no backoff written, no error recorded, B still owns the claim
        assertThat(service.marquerEchec(e.getId(), a.jeton(), 1, "stale failure")).isFalse();
        OutboxEvent mid = reload(e);
        assertThat(mid.getClaimedBy()).isEqualTo(b.jeton());
        assertThat(mid.getLastError()).isNull();
        assertThat(mid.getStatut()).isEqualTo(StatutOutbox.EN_ATTENTE);
        // stale success callback: not marked sent
        assertThat(service.marquerEnvoye(e.getId(), a.jeton())).isFalse();
        assertThat(reload(e).getStatut()).isEqualTo(StatutOutbox.EN_ATTENTE);

        assertThat(service.marquerEnvoye(e.getId(), b.jeton())).isTrue();
        // and once sent, a stale failure can never reopen it
        assertThat(service.marquerEchec(e.getId(), b.jeton(), 2, "after sent")).isFalse();
        assertThat(reload(e).getStatut()).isEqualTo(StatutOutbox.ENVOYE);
    }

    @Test
    void workerWhoseClaimIsTakenOverDuringTheSend_doesNotMarkTheEventSent() throws Exception {
        OutboxEvent e = publish(UUID.randomUUID());
        org.mockito.Mockito.doAnswer(inv -> {
            // while A's send is in flight its claim times out and worker B takes over and completes
            clock.advance(Duration.ofMinutes(3));
            Reclamation b = service.reclamerSuivant(10).orElseThrow();
            assertThat(service.marquerEnvoye(b.message().id(), b.jeton())).isTrue();
            return null;
        }).when(publisher).publier(any());

        assertThat(scheduler.executer()).isEqualTo(new OutboxScheduler.Bilan(0, 0)); // A's late success is ignored

        OutboxEvent r = reload(e);
        assertThat(r.getStatut()).isEqualTo(StatutOutbox.ENVOYE);
        assertThat(r.getAttempts()).isEqualTo(2);
    }

    @Test
    void abandonedClaim_isRecoveredAndPublishedWithTheSameEventId() throws Exception {
        OutboxEvent e = publish(UUID.randomUUID());
        service.reclamerSuivant(10).orElseThrow(); // worker dies right after claiming

        assertThat(scheduler.executer()).isEqualTo(new OutboxScheduler.Bilan(0, 0)); // claim still valid
        verify(publisher, never()).publier(any());

        clock.advance(Duration.ofMinutes(3));
        assertThat(scheduler.executer()).isEqualTo(new OutboxScheduler.Bilan(1, 0));

        assertThat(sentEventIds()).containsExactly(e.getEventId());
        assertThat(reload(e).getStatut()).isEqualTo(StatutOutbox.ENVOYE);
        assertThat(reload(e).getAttempts()).isEqualTo(2);
    }

    @Test
    void ridePublishedAlwaysPrecedesRideCancelled_evenWhenItsClaimExpiresAndIsRetaken() throws Exception {
        UUID trip = UUID.randomUUID();
        OutboxEvent published = publish(trip);
        service.enregistrerRideCancelled(trip(trip));
        OutboxEvent cancelled = repository.findAll().stream().filter(o -> !o.getId().equals(published.getId()))
                .findFirst().orElseThrow();

        Reclamation a = service.reclamerSuivant(10).orElseThrow();
        assertThat(a.message().eventId()).isEqualTo(published.getEventId());
        assertThat(service.reclamerSuivant(10)).isEmpty(); // successor blocked while the head is claimed

        clock.advance(Duration.ofMinutes(3)); // A's claim lapses: the head is retaken, never skipped
        Reclamation b = service.reclamerSuivant(10).orElseThrow();
        assertThat(b.message().eventId()).isEqualTo(published.getEventId());
        assertThat(service.reclamerSuivant(10)).isEmpty();

        assertThat(service.marquerEnvoye(published.getId(), a.jeton())).isFalse();
        assertThat(service.marquerEchec(published.getId(), b.jeton(), 2, "broker down")).isTrue();
        assertThat(service.reclamerSuivant(10)).isEmpty(); // head in backoff still blocks the cancellation
        assertThat(reload(cancelled).getStatut()).isEqualTo(StatutOutbox.EN_ATTENTE);

        clock.advance(Duration.ofMinutes(2));
        Reclamation c = service.reclamerSuivant(10).orElseThrow();
        assertThat(c.message().eventId()).isEqualTo(published.getEventId());
        assertThat(service.marquerEnvoye(published.getId(), c.jeton())).isTrue();
        assertThat(service.reclamerSuivant(10).orElseThrow().message().eventId()).isEqualTo(cancelled.getEventId());
    }

    @Test
    void slowSequentialProcessing_beyondTheClaimTimeout_neverLosesAClaimOrDuplicates() throws Exception {
        UUID trip = UUID.randomUUID();
        OutboxEvent first = publish(trip);
        service.enregistrerRideCancelled(trip(trip));
        OutboxEvent second = repository.findAll().stream().filter(o -> !o.getId().equals(first.getId()))
                .findFirst().orElseThrow();
        OutboxEvent other = publish(UUID.randomUUID());
        org.mockito.Mockito.doAnswer(inv -> {
            clock.advance(Duration.ofSeconds(90)); // each send is slow: 3 sends take 4.5 min > 2 min timeout
            return null;
        }).when(publisher).publier(any());

        assertThat(scheduler.executer()).isEqualTo(new OutboxScheduler.Bilan(3, 0));

        verify(publisher, times(3)).publier(any());
        assertThat(sentEventIds()).containsExactlyInAnyOrder(first.getEventId(), second.getEventId(),
                other.getEventId());
        assertThat(sentEventIds().indexOf(first.getEventId())).isLessThan(sentEventIds().indexOf(second.getEventId()));
        for (OutboxEvent e : List.of(first, second, other)) {
            assertThat(reload(e).getStatut()).isEqualTo(StatutOutbox.ENVOYE);
            assertThat(reload(e).getAttempts()).isEqualTo(1); // every claim was fresh when used
        }
    }

    @Test
    void publisherCanBeDisabled_withoutDisablingStorage() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(OutboxService.class, () -> service)
                .withBean(OutboxMessagePublisher.class, () -> publisher)
                .withUserConfiguration(OutboxScheduler.class);

        runner.withPropertyValues("carpooling.outbox.publisher.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(OutboxScheduler.class));
        runner.run(ctx -> assertThat(ctx).hasSingleBean(OutboxScheduler.class));
        assertThat(OutboxScheduler.class.getAnnotation(ConditionalOnProperty.class).prefix())
                .isEqualTo("carpooling.outbox.publisher");

        publish(UUID.randomUUID()); // storage is independent of the dispatch flag
        assertThat(repository.count()).isEqualTo(1);
    }
}
