package tn.esprit.campride.communication.messaging;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Enveloppe commune des événements publiés par les autres services (exchange topic), voir contracts/CONTRACTS.md.
 * Seul eventId est obligatoire ; les autres champs dépendent du type d'événement. Les identifiants du contrat
 * (outingId, tripId) et les anciens noms (sortieId, trajetId) sont acceptés.
 *
 * @param userId     utilisateur principal concerné (acteur ou bénéficiaire : passager, participant, organisateur...)
 * @param recipients destinataires explicites (ex. passagers d'un trajet annulé)
 * @param sortieId   UUID de la sortie camping ({@code outingId})
 * @param driverId   conducteur, pour les événements Carpooling
 * @param data       informations libres (titre, statut...) utilisées pour le texte de la notification
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EventEnvelope(
        UUID eventId,
        String eventType,
        Instant occurredAt,
        UUID userId,
        List<UUID> recipients,
        @JsonAlias("outingId") UUID sortieId,
        UUID reservationId,
        @JsonAlias("tripId") UUID trajetId,
        Map<String, Object> data,
        UUID driverId) {

    public EventEnvelope(UUID eventId, String eventType, Instant occurredAt, UUID userId, List<UUID> recipients,
                         UUID sortieId, UUID reservationId, UUID trajetId, Map<String, Object> data) {
        this(eventId, eventType, occurredAt, userId, recipients, sortieId, reservationId, trajetId, data, null);
    }
}
