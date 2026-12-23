package tn.esprit.campride.communication.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.communication.domain.Conversation;
import tn.esprit.campride.communication.domain.ProcessedEvent;
import tn.esprit.campride.communication.repository.ProcessedEventRepository;
import tn.esprit.campride.communication.service.ConversationService;
import tn.esprit.campride.communication.service.NotificationService;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Transforme les 11 événements consommés en conversations / notifications.
 * Tout est dans une seule transaction avec le marqueur de déduplication : si le traitement échoue,
 * rien n'est enregistré et RabbitMQ rejoue le message (puis dead-letter queue après 3 échecs).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EventProcessor {

    private final ProcessedEventRepository processed;
    private final ConversationService conversations;
    private final NotificationService notifications;

    @Transactional
    public void process(EventEnvelope raw, String routingKey) {
        if (processed.existsById(raw.eventId())) {
            log.info("Événement {} déjà traité : ignoré", raw.eventId());
            return;
        }
        String type = resolveType(raw, routingKey);
        // le type est déduit de la clé de routage si l'émetteur ne l'a pas mis dans le message
        // les anciens messages Carpooling ne portent que driverId
        UUID userId = raw.userId() == null && type.startsWith("Ride") ? raw.driverId() : raw.userId();
        EventEnvelope e = new EventEnvelope(raw.eventId(), type, raw.occurredAt(), userId,
                raw.recipients(), raw.sortieId(), raw.reservationId(), raw.trajetId(), raw.data(), raw.driverId());
        switch (type) {
            case "RidePublished" -> notifyUsers(single(e), e, "Trajet publié",
                    "Votre trajet a bien été publié.");
            case "RideCancelled" -> notifyUsers(targets(e), e, "Trajet annulé",
                    "Un trajet auquel vous étiez inscrit a été annulé.");
            case "ReservationConfirmed" -> notifyUsers(targets(e), e, "Réservation confirmée",
                    "Votre place est réservée.");
            case "ReservationCancelled" -> notifyUsers(targets(e), e, "Réservation annulée",
                    "Votre réservation a été annulée.");
            case "PaymentSucceeded" -> notifyUsers(targets(e), e, "Paiement accepté",
                    "Votre paiement a été accepté.");
            case "PaymentFailed" -> notifyUsers(targets(e), e, "Paiement refusé",
                    "Votre paiement a échoué : la réservation n'est pas confirmée.");
            case "RefundCompleted" -> notifyUsers(targets(e), e, "Remboursement effectué",
                    "Votre paiement a été remboursé.");
            case "OutingCreated" -> onOutingCreated(e);
            case "OutingChanged" -> onOutingChanged(e);
            case "ParticipantJoined" -> onParticipantJoined(e);
            case "ParticipantLeft" -> onParticipantLeft(e);
            case "ContributionUpdated" -> notifyUsers(targets(e), e,
                    "Matériel mis à jour", "Une contribution au matériel de la sortie a changé.");
            default -> {
                log.warn("Type d'événement inconnu '{}' (routingKey={}) : ignoré", type, routingKey);
                return;
            }
        }
        processed.save(new ProcessedEvent(e.eventId()));
    }

    private void onOutingCreated(EventEnvelope e) {
        UUID sortieId = need(e.sortieId(), "sortieId");
        Conversation c = conversations.ensureForOuting(sortieId, text(e, "titre", "Sortie camping"));
        if (e.userId() != null) {
            conversations.addMember(c.getId(), e.userId());
        }
        notifyUsers(single(e), e, "Sortie créée",
                "Votre sortie « " + c.getTitre() + " » est créée. Une conversation de groupe est ouverte.");
    }

    private void onOutingChanged(EventEnvelope e) {
        boolean annulee = "ANNULEE".equals(text(e, "statut", ""));
        notifyUsers(outingMembers(need(e.sortieId(), "sortieId"), null), e,
                annulee ? "Sortie annulée" : "Sortie modifiée",
                "La sortie « " + text(e, "titre", "camping") + " » a été " + (annulee ? "annulée." : "modifiée."));
    }

    private void onParticipantJoined(EventEnvelope e) {
        UUID sortieId = need(e.sortieId(), "sortieId");
        UUID joiner = need(e.userId(), "userId");
        Conversation c = conversations.ensureForOuting(sortieId, text(e, "titre", "Sortie camping"));
        conversations.addMember(c.getId(), joiner);
        notifyUsers(List.of(joiner), e, "Inscription confirmée",
                "Vous avez rejoint la sortie « " + c.getTitre() + " ».");
        notifyUsers(outingMembers(sortieId, joiner), e, "Nouveau participant",
                "Un nouveau participant a rejoint la sortie « " + c.getTitre() + " ».");
    }

    private void onParticipantLeft(EventEnvelope e) {
        UUID sortieId = need(e.sortieId(), "sortieId");
        UUID leaver = need(e.userId(), "userId");
        Optional<Conversation> c = conversations.findByOuting(sortieId);
        if (c.isEmpty()) {
            return;
        }
        conversations.removeMember(c.get().getId(), leaver);
        notifyUsers(List.of(leaver), e, "Participation annulée",
                "Vous avez quitté la sortie « " + c.get().getTitre() + " ».");
        notifyUsers(outingMembers(sortieId, null), e, "Un participant est parti",
                "Un participant a quitté la sortie « " + c.get().getTitre() + " ».");
    }

    // ---------- helpers ----------

    private void notifyUsers(List<UUID> users, EventEnvelope e, String titre, String contenu) {
        if (users.isEmpty()) {
            log.info("Événement {} : aucun destinataire", e.eventId());
            return;
        }
        notifications.notifyUsers(users, resolveType(e, null), titre, contenu, e.sortieId(), e.eventId());
    }

    private List<UUID> single(EventEnvelope e) {
        return e.userId() == null ? List.of() : List.of(e.userId());
    }

    /** userId et destinataires explicites, sans doublon ; jamais toute la sortie quand les cibles manquent. */
    private List<UUID> targets(EventEnvelope e) {
        Set<UUID> out = new LinkedHashSet<>();
        if (e.userId() != null) {
            out.add(e.userId());
        }
        if (e.recipients() != null) {
            e.recipients().stream().filter(Objects::nonNull).forEach(out::add);
        }
        return List.copyOf(out);
    }

    /** Membres de la conversation de la sortie (liste vide si elle n'existe pas encore). */
    private List<UUID> outingMembers(UUID sortieId, UUID excluded) {
        return conversations.findByOuting(sortieId)
                .map(c -> conversations.memberIds(c.getId()).stream()
                        .filter(id -> !id.equals(excluded)).toList())
                .orElse(List.of());
    }

    private static String resolveType(EventEnvelope e, String routingKey) {
        if (e.eventType() != null && !e.eventType().isBlank()) {
            return e.eventType().trim();
        }
        if (routingKey == null) {
            return "";
        }
        // "payment.succeeded" -> "PaymentSucceeded"
        StringBuilder sb = new StringBuilder();
        for (String part : routingKey.split("[._-]")) {
            if (!part.isEmpty()) {
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1).toLowerCase());
            }
        }
        return sb.toString();
    }

    private static UUID need(UUID value, String name) {
        if (value == null) {
            throw new IllegalArgumentException("Champ obligatoire manquant : " + name);
        }
        return value;
    }

    private static String text(EventEnvelope e, String key, String fallback) {
        Map<String, Object> data = e.data();
        Object v = data == null ? null : data.get(key);
        return v == null || v.toString().isBlank() ? fallback : v.toString();
    }
}
