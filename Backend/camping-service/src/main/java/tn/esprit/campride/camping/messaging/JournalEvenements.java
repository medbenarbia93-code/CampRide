package tn.esprit.campride.camping.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.camping.entity.SortieCamping;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

    public void sortieCreee(SortieCamping s) {
        ecrire("outing.created", "OutingCreated", s, s.getOrganisateurId(), List.of(s.getOrganisateurId()));
    }

    /** Also announces a cancellation: data.statut is then ANNULEE. */
    public void sortieModifiee(SortieCamping s, Collection<UUID> participants) {
        ecrire("outing.changed", "OutingChanged", s, s.getOrganisateurId(), participants);
    }

    public void participantInscrit(SortieCamping s, UUID participant) {
        ecrire("participant.joined", "ParticipantJoined", s, participant,
                List.of(participant, s.getOrganisateurId()));
    }

    public void participantParti(SortieCamping s, UUID participant) {
        ecrire("participant.left", "ParticipantLeft", s, participant, List.of(participant, s.getOrganisateurId()));
    }

    private void ecrire(String cle, String type, SortieCamping s, UUID utilisateur, Collection<UUID> destinataires) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("titre", s.getTitre());
        data.put("statut", s.statutAu(LocalDate.now(horloge)).name());
        Evenement evenement = new Evenement(UUID.randomUUID(), type, Instant.now(horloge), utilisateur,
                destinataires.stream().distinct().toList(), s.getId(), s.getOrganisateurId(), data);
        try {
            outbox.save(new EvenementSortant(evenement.eventId(), s.getId(), cle,
                    json.writeValueAsString(evenement), LocalDateTime.now(horloge)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Event cannot be serialized", e);
        }
    }
}
