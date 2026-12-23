package tn.esprit.campride.communication;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import tn.esprit.campride.communication.domain.Notification;
import tn.esprit.campride.communication.messaging.EventEnvelope;
import tn.esprit.campride.communication.messaging.EventProcessor;
import tn.esprit.campride.communication.repository.ConversationMemberRepository;
import tn.esprit.campride.communication.repository.ConversationRepository;
import tn.esprit.campride.communication.repository.NotificationRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class EventProcessorTest extends AbstractSpringTest {

    @Autowired EventProcessor processor;
    @Autowired ConversationRepository conversations;
    @Autowired ConversationMemberRepository members;
    @Autowired NotificationRepository notifications;
    @Autowired ObjectMapper mapper;

    private static EventEnvelope event(UUID eventId, String type, UUID userId, UUID sortieId, Map<String, Object> data) {
        return new EventEnvelope(eventId, type, Instant.now(), userId, null, sortieId, null, null, data);
    }

    private long countFor(UUID userId) {
        return notifications.findByUserId(userId, PageRequest.of(0, 50)).getTotalElements();
    }

    @Test
    void outingCreated_opensConversationAndNotifiesOrganizer() {
        UUID sortie = UUID.randomUUID(), organizer = UUID.randomUUID();

        processor.process(event(UUID.randomUUID(), "OutingCreated", organizer, sortie,
                Map.of("titre", "Week-end Tabarka")), "outing.created");

        var conversation = conversations.findBySortieId(sortie).orElseThrow();
        assertThat(conversation.getTitre()).isEqualTo("Week-end Tabarka");
        assertThat(members.existsByConversationIdAndUserId(conversation.getId(), organizer)).isTrue();
        assertThat(countFor(organizer)).isEqualTo(1);
    }

    @Test
    void sameEventDeliveredTwice_isProcessedOnce() {
        UUID user = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        EventEnvelope e = event(eventId, "PaymentSucceeded", user, null, null);

        processor.process(e, "payment.succeeded");
        processor.process(e, "payment.succeeded");

        assertThat(countFor(user)).isEqualTo(1);
    }

    @Test
    void typeIsDerivedFromRoutingKeyWhenMissing() {
        UUID user = UUID.randomUUID();

        processor.process(event(UUID.randomUUID(), null, user, null, null), "payment.failed");

        var n = notifications.findByUserId(user, PageRequest.of(0, 10)).getContent().get(0);
        assertThat(n.getType()).isEqualTo("PaymentFailed");
    }

    @Test
    void participantJoinedThenLeft_updatesMembershipAndNotifiesOthers() {
        UUID sortie = UUID.randomUUID(), organizer = UUID.randomUUID(), guest = UUID.randomUUID();
        processor.process(event(UUID.randomUUID(), "OutingCreated", organizer, sortie, Map.of("titre", "Sortie")),
                "outing.created");

        processor.process(event(UUID.randomUUID(), "ParticipantJoined", guest, sortie, null), "participant.joined");
        var conversation = conversations.findBySortieId(sortie).orElseThrow();
        assertThat(members.existsByConversationIdAndUserId(conversation.getId(), guest)).isTrue();
        assertThat(countFor(organizer)).isEqualTo(2); // sortie créée + nouveau participant
        assertThat(countFor(guest)).isEqualTo(1);     // inscription confirmée

        processor.process(event(UUID.randomUUID(), "ParticipantLeft", guest, sortie, null), "participant.left");
        assertThat(members.existsByConversationIdAndUserId(conversation.getId(), guest)).isFalse();
    }

    @Test
    void rideCancelled_notifiesAllExplicitRecipients() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        EventEnvelope e = new EventEnvelope(UUID.randomUUID(), "RideCancelled", Instant.now(), null,
                List.of(a, b), null, null, UUID.randomUUID(), null);

        processor.process(e, "ride.cancelled");

        assertThat(countFor(a)).isEqualTo(1);
        assertThat(countFor(b)).isEqualTo(1);
    }

    @Test
    void unknownEvent_isIgnoredWithoutError() {
        UUID user = UUID.randomUUID();

        processor.process(event(UUID.randomUUID(), "SomethingElse", user, null, null), "something.else");

        assertThat(countFor(user)).isZero();
    }

    /** Désérialisation réelle : noms du contrat (outingId, tripId) comme anciens messages. */
    private void publier(String routingKey, String json) throws Exception {
        processor.process(mapper.readValue(json, EventEnvelope.class), routingKey);
    }

    @Test
    void contractNamesAreReadAndOldRideMessagesNotifyTheDriver() throws Exception {
        UUID driver = UUID.randomUUID(), outing = UUID.randomUUID(), trip = UUID.randomUUID();
        EventEnvelope read = mapper.readValue("""
                {"eventId":"%s","outingId":"%s","tripId":"%s","driverId":"%s"}
                """.formatted(UUID.randomUUID(), outing, trip, driver), EventEnvelope.class);
        assertThat(read.sortieId()).isEqualTo(outing);
        assertThat(read.trajetId()).isEqualTo(trip);

        publier("ride.published", """
                {"eventId":"%s","occurredAt":"2026-12-14T10:15:30Z","tripId":"%s","driverId":"%s"}
                """.formatted(UUID.randomUUID(), trip, driver));

        assertThat(countFor(driver)).isEqualTo(1);
    }

    @Test
    void paymentAndRefundNotifyThePassenger_reservationAlsoTheDriver() throws Exception {
        UUID passenger = UUID.randomUUID(), driver = UUID.randomUUID();
        publier("refund.completed", """
                {"eventId":"%s","userId":"%s"}""".formatted(UUID.randomUUID(), passenger));
        publier("reservation.cancelled", """
                {"eventId":"%s","userId":"%s","recipients":["%s","%s"]}
                """.formatted(UUID.randomUUID(), passenger, driver, passenger));

        assertThat(countFor(passenger)).isEqualTo(2);
        assertThat(countFor(driver)).isEqualTo(1);
    }

    @Test
    void cancelledOutingNotifiesMembers_andContributionOnlyItsTargets() throws Exception {
        UUID outing = UUID.randomUUID(), organizer = UUID.randomUUID(), guest = UUID.randomUUID(),
                other = UUID.randomUUID();
        processor.process(event(UUID.randomUUID(), "OutingCreated", organizer, outing, null), "outing.created");
        processor.process(event(UUID.randomUUID(), "ParticipantJoined", guest, outing, null), "participant.joined");
        processor.process(event(UUID.randomUUID(), "ParticipantJoined", other, outing, null), "participant.joined");
        long before = countFor(other);

        publier("contribution.updated", """
                {"eventId":"%s","outingId":"%s","userId":"%s","recipients":["%s","%s"]}
                """.formatted(UUID.randomUUID(), outing, guest, organizer, guest));
        assertThat(countFor(other)).isEqualTo(before);

        publier("outing.changed", """
                {"eventId":"%s","outingId":"%s","data":{"titre":"Sortie","statut":"ANNULEE"}}
                """.formatted(UUID.randomUUID(), outing));
        assertThat(notifications.findByUserId(other, PageRequest.of(0, 50)).getContent())
                .extracting(Notification::getTitre).contains("Sortie annulée");
    }
}
