package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher;
import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher.PublicationException;
import tn.esprit.campride.carpooling.service.OutboxService.MessageSortant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Dispatches outbox events in bounded batches. It is not transactional: claiming and completing are short
 * transactions in {@link OutboxService}, and the broker call happens between them. Disabling it
 * (carpooling.outbox.publisher.enabled=false) stops dispatch only; events keep being stored.
 */
@Component
@ConditionalOnProperty(prefix = "carpooling.outbox.publisher", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class OutboxScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxScheduler.class);

    public record Bilan(int envoyes, int echecs) {
    }

    private final OutboxService outboxService;
    private final OutboxMessagePublisher publisher;
    private final int batchSize;

    public OutboxScheduler(OutboxService outboxService, OutboxMessagePublisher publisher,
                           @Value("${carpooling.outbox.publisher.batch-size:50}") int batchSize) {
        this.outboxService = outboxService;
        this.publisher = publisher;
        this.batchSize = Math.max(1, batchSize);
    }

    /** Delay between runs (ISO-8601 duration). */
    @Scheduled(fixedDelayString = "${carpooling.outbox.publisher.fixed-delay:PT5S}")
    void planifie() {
        try {
            Bilan b = executer();
            if (b.envoyes() > 0 || b.echecs() > 0) {
                log.info("Outbox : {} evenements publies, {} echecs", b.envoyes(), b.echecs());
            }
        } catch (RuntimeException e) {
            log.warn("Publication outbox interrompue : {}", e.toString());
        }
    }

    /** Repeats bounded batches until nothing more is dispatchable (failed events are backed off, so it ends). */
    public Bilan executer() {
        String worker = UUID.randomUUID().toString();
        int envoyes = 0;
        int echecs = 0;
        while (true) {
            List<MessageSortant> lot = outboxService.reclamer(worker, batchSize);
            for (MessageSortant m : lot) {
                try {
                    publisher.publier(m);
                } catch (PublicationException | RuntimeException e) {
                    echecs++;
                    log.warn("Publication de l'evenement {} ({}) echouee, tentative {} : {}",
                            m.eventId(), m.eventType(), m.attempts(), e.getMessage());
                    outboxService.marquerEchec(m.id(), worker, m.attempts(), e.toString());
                    continue;
                }
                // a failure here leaves the claim to expire; the event is then re-sent with the same eventId
                if (outboxService.marquerEnvoye(m.id(), worker)) {
                    envoyes++;
                }
            }
            if (lot.size() < batchSize) {
                return new Bilan(envoyes, echecs);
            }
        }
    }
}
