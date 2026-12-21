package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher;
import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher.PublicationException;
import tn.esprit.campride.carpooling.service.OutboxService.MessageSortant;
import tn.esprit.campride.carpooling.service.OutboxService.Reclamation;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Dispatches outbox events one claim at a time. It is not transactional: claiming, verifying and completing are
 * short transactions in {@link OutboxService}, and the broker call happens between them, outside any transaction. Disabling it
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

    /**
     * Claims and dispatches one event at a time until nothing more is dispatchable (failed events are backed
     * off, so it ends). Each event is claimed right before it is sent and its ownership is re-verified just
     * before the broker call; results are applied only with the claim's own token.
     */
    public Bilan executer() {
        int envoyes = 0;
        int echecs = 0;
        while (true) {
            Optional<Reclamation> next = outboxService.reclamerSuivant(batchSize);
            if (next.isEmpty()) {
                return new Bilan(envoyes, echecs);
            }
            Reclamation r = next.get();
            MessageSortant m = r.message();
            if (!outboxService.reclamationValide(m.id(), r.jeton())) {
                log.warn("Evenement {} : reclamation perdue avant publication, abandon", m.eventId());
                continue; // another worker owns it now (or the claim lapsed and it is simply claimable again)
            }
            try {
                publisher.publier(m);
            } catch (PublicationException | RuntimeException e) {
                echecs++;
                log.warn("Publication de l'evenement {} ({}) echouee, tentative {} : {}",
                        m.eventId(), m.eventType(), m.attempts(), e.getMessage());
                outboxService.marquerEchec(m.id(), r.jeton(), m.attempts(), e.toString());
                continue;
            }
            // a lost claim here means the event may be re-sent with the same eventId (at-least-once)
            if (outboxService.marquerEnvoye(m.id(), r.jeton())) {
                envoyes++;
            }
        }
    }
}
