package tn.esprit.campride.communication;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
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
}
