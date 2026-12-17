package tn.esprit.campride.carpooling.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import tn.esprit.campride.carpooling.entity.OutboxEvent;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.enums.StatutOutbox;
import tn.esprit.campride.carpooling.messaging.RideCancelledEvent;
import tn.esprit.campride.carpooling.messaging.RidePublishedEvent;
import tn.esprit.campride.carpooling.repository.OutboxEventRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Outbox writes (always inside the caller's business transaction, never touching the broker) and the short
 * claim / complete / fail transactions used by the publisher.
 */
@Service
@Transactional(readOnly = true)
public class OutboxService {

    public static final String RIDE_PUBLISHED = "RidePublished";
    public static final String RIDE_CANCELLED = "RideCancelled";
    public static final String RK_RIDE_PUBLISHED = "ride.published";
    public static final String RK_RIDE_CANCELLED = "ride.cancelled";
    private static final int MAX_ERROR_LENGTH = 500;

    /** What the publisher needs; detached from persistence on purpose. */
    public record MessageSortant(Long id, UUID eventId, String eventType, String routingKey, String payload,
                                 int attempts) {
    }

    private final OutboxEventRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Duration claimTimeout;
    private final Duration initialDelay;
    private final Duration maxDelay;

    public OutboxService(OutboxEventRepository repository, ObjectMapper objectMapper, Clock clock,
                         @Value("${carpooling.outbox.claim-timeout:PT2M}") Duration claimTimeout,
                         @Value("${carpooling.outbox.retry.initial-delay:PT5S}") Duration initialDelay,
                         @Value("${carpooling.outbox.retry.max-delay:PT15M}") Duration maxDelay) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.claimTimeout = claimTimeout;
        this.initialDelay = initialDelay;
        this.maxDelay = maxDelay;
    }

    /** MANDATORY: an outbox row only ever exists atomically with the business change that produced it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enregistrerRidePublished(Trajet t) {
        UUID eventId = UUID.randomUUID();
        enregistrer(t.getId(), eventId, RIDE_PUBLISHED, RK_RIDE_PUBLISHED, new RidePublishedEvent(
                eventId, Instant.now(clock), t.getId(), t.getSortieId(), t.getConducteurId()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enregistrerRideCancelled(Trajet t) {
        UUID eventId = UUID.randomUUID();
        enregistrer(t.getId(), eventId, RIDE_CANCELLED, RK_RIDE_CANCELLED, new RideCancelledEvent(
                eventId, Instant.now(clock), t.getId(), t.getSortieId(), t.getConducteurId()));
    }

    private void enregistrer(UUID aggregateId, UUID eventId, String type, String routingKey, Object event) {
        LocalDateTime now = LocalDateTime.now(clock);
        OutboxEvent o = new OutboxEvent();
        o.setEventId(eventId);
        o.setAggregateId(aggregateId);
        o.setEventType(type);
        o.setRoutingKey(routingKey);
        try {
            o.setPayload(objectMapper.writeValueAsString(event));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Serialisation de l'evenement " + type + " impossible", e);
        }
        o.setStatut(StatutOutbox.EN_ATTENTE);
        o.setCreatedAt(now);
        o.setNextAttemptAt(now);
        repository.saveAndFlush(o);
    }

    /** Claims up to {@code limit} dispatchable events; abandoned claims older than the timeout are retaken. */
    @Transactional
    public List<MessageSortant> reclamer(String worker, int limit) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime expiry = now.minus(claimTimeout);
        List<MessageSortant> claimed = new ArrayList<>();
        for (Long id : repository.findClaimable(StatutOutbox.EN_ATTENTE, now, expiry, PageRequest.of(0, limit))) {
            if (repository.claim(id, worker, now, expiry, StatutOutbox.EN_ATTENTE) == 1) {
                OutboxEvent o = repository.findById(id).orElseThrow();
                claimed.add(new MessageSortant(o.getId(), o.getEventId(), o.getEventType(), o.getRoutingKey(),
                        o.getPayload(), o.getAttempts()));
            }
        }
        return claimed;
    }

    /** @return false when the claim was lost (timed out and retaken), in which case nothing is changed */
    @Transactional
    public boolean marquerEnvoye(Long id, String worker) {
        return repository.markSent(id, worker, LocalDateTime.now(clock), StatutOutbox.ENVOYE,
                StatutOutbox.EN_ATTENTE) == 1;
    }

    /** Releases the claim and schedules the next attempt with capped exponential backoff. */
    @Transactional
    public boolean marquerEchec(Long id, String worker, int attempts, String erreur) {
        String error = erreur == null ? null : erreur.substring(0, Math.min(erreur.length(), MAX_ERROR_LENGTH));
        return repository.markFailed(id, worker, LocalDateTime.now(clock).plus(delaiAvantNouvelEssai(attempts)),
                error, StatutOutbox.EN_ATTENTE) == 1;
    }

    /** initial * 2^(attempts-1), never above the configured maximum. */
    Duration delaiAvantNouvelEssai(int attempts) {
        long factor = 1L << Math.min(Math.max(attempts - 1, 0), 20);
        Duration d = initialDelay.multipliedBy(factor);
        return d.compareTo(maxDelay) > 0 ? maxDelay : d;
    }
}
