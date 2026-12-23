package tn.esprit.campride.equipment.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.equipment.entity.ContributionMateriel;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/** Writes events to the outbox, only inside the transaction of the change they describe. */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class JournalEvenements {

    private final EvenementSortantRepository outbox;
    private final ObjectMapper json;
    private final Clock horloge;

    public JournalEvenements(EvenementSortantRepository outbox, ObjectMapper json, Clock horloge) {
        this.outbox = outbox;
        this.json = json;
        this.horloge = horloge;
    }

    /** Targets the organiser (when known) and the contributor. */
    public void contributionModifiee(ContributionMateriel c, UUID organisateurId) {
        List<UUID> destinataires = Stream.of(organisateurId, c.getUtilisateurId())
                .filter(Objects::nonNull).distinct().toList();
        Evenement evenement = new Evenement(UUID.randomUUID(), "ContributionUpdated", Instant.now(horloge),
                c.getUtilisateurId(), destinataires, c.getBesoin().getSortieId(), c.getId(), c.getBesoin().getId(),
                Map.of("quantite", c.getQuantiteProposee(), "statut", c.getStatut().name()));
        try {
            outbox.save(new EvenementSortant(evenement.eventId(), c.getBesoin().getId(), "contribution.updated",
                    json.writeValueAsString(evenement), LocalDateTime.now(horloge)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Event cannot be serialized", e);
        }
    }
}
