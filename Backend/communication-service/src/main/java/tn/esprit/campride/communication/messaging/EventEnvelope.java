package tn.esprit.campride.communication.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Enveloppe commune des événements publiés par les autres services (exchange topic).
 * Seul eventId est obligatoire ; les autres champs dépendent du type d'événement.
 *
 * @param userId     utilisateur principal concerné (passager, conducteur, participant, organisateur...)
 * @param recipients destinataires explicites (ex. passagers d'un trajet annulé) ; prioritaire sur userId
 * @param sortieId   UUID de la sortie camping, pour les événements Camping / Equipment
 * @param data       informations libres (titre, message...) utilisées pour le texte de la notification
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EventEnvelope(
        UUID eventId,
        String eventType,
        Instant occurredAt,
        UUID userId,
        List<UUID> recipients,
        UUID sortieId,
        UUID reservationId,
        UUID trajetId,
        Map<String, Object> data) {
}
