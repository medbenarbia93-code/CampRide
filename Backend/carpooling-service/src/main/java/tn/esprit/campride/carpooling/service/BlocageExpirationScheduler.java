package tn.esprit.campride.carpooling.service;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Periodically releases expired seat holds, trip by trip, in bounded batches. Not transactional itself. */
@Component
@ConditionalOnProperty(prefix = "carpooling.blocages.expiration", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class BlocageExpirationScheduler {

    private static final Logger log = LoggerFactory.getLogger(BlocageExpirationScheduler.class);

    public record Bilan(int trajets, int blocages, int echecs) {
    }

    private final BlocageExpirationService expirationService;
    private final int batchSize;

    public BlocageExpirationScheduler(BlocageExpirationService expirationService,
                                      @Value("${carpooling.blocages.expiration.batch-size:100}") int batchSize) {
        this.expirationService = expirationService;
        this.batchSize = Math.max(1, batchSize);
    }

    /** Delay between runs (ISO-8601 duration, e.g. PT30S). Active only when scheduling is enabled. */
    @Scheduled(fixedDelayString = "${carpooling.blocages.expiration.fixed-delay:PT30S}")
    void planifie() {
        try {
            Bilan b = executer();
            if (b.blocages() > 0 || b.echecs() > 0) {
                log.info("Expiration des blocages : {} blocages sur {} trajets, {} echecs",
                        b.blocages(), b.trajets(), b.echecs());
            }
        } catch (RuntimeException e) {
            log.warn("Expiration des blocages interrompue : {}", e.toString());
        }
    }

    /** One full pass; a failing trip is skipped and never prevents the others from being processed. */
    public Bilan executer() {
        int trajets = 0;
        int blocages = 0;
        int echecs = 0;
        UUID after = new UUID(0L, 0L);
        while (true) {
            List<UUID> ids = expirationService.trajetsAvecBlocagesExpires(after, batchSize);
            for (UUID id : ids) {
                try {
                    int n = expirationService.expirerPourTrajet(id);
                    if (n > 0) {
                        trajets++;
                        blocages += n;
                    }
                } catch (RuntimeException e) {
                    echecs++;
                    log.warn("Expiration impossible pour le trajet {} : {}", id, e.toString());
                }
            }
            if (ids.size() < batchSize) {
                return new Bilan(trajets, blocages, echecs);
            }
            after = ids.get(ids.size() - 1);
        }
    }
}
