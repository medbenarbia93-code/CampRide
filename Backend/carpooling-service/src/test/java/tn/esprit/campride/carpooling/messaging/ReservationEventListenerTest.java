package tn.esprit.campride.carpooling.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import tn.esprit.campride.carpooling.exception.EvenementReservationRejeteException;
import tn.esprit.campride.carpooling.service.ReservationEventService;
import tn.esprit.campride.carpooling.service.ReservationEventService.Resultat;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.dao.DataIntegrityViolationException;

/** Offline: no broker, no Spring context; the listener is invoked directly like the container would. */
class ReservationEventListenerTest {

    ReservationEventService service = mock(ReservationEventService.class);
    ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    ReservationEventListener listener;

    @BeforeEach
    void setUp() {
        listener = new ReservationEventListener(service, mapper);
    }

    private Message message(String routingKey, String json) {
        MessageProperties p = new MessageProperties();
        p.setReceivedRoutingKey(routingKey);
        return new Message(json.getBytes(StandardCharsets.UTF_8), p);
    }

    private static final UUID EVENT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RESERVATION = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID TRIP = UUID.fromString("33333333-3333-3333-3333-333333333333");

    private static final String CONFIRMED_JSON = "{\"eventId\":\"" + EVENT + "\",\"occurredAt\":\"2030-01-01T10:00:00Z\","
            + "\"reservationId\":\"" + RESERVATION + "\",\"tripId\":\"" + TRIP + "\",\"extra\":1}";
    private static final String CANCELLED_JSON = "{\"eventId\":\"" + EVENT + "\",\"occurredAt\":\"2030-01-01T10:00:00Z\","
            + "\"reservationId\":\"" + RESERVATION + "\",\"tripId\":\"" + TRIP + "\",\"nombrePlaces\":2,\"motif\":\"x\"}";

    @Test
    void confirmedMessage_isDeserializedAndDelegated() throws Exception {
        when(service.confirmer(any())).thenReturn(Resultat.CONFIRME);

        listener.onMessage(message(ReservationMessagingConfig.RK_CONFIRMED, CONFIRMED_JSON));

        verify(service).confirmer(new ReservationConfirmedEvent(EVENT, Instant.parse("2030-01-01T10:00:00Z"),
                RESERVATION, TRIP));
    }

    @Test
    void cancelledMessage_isDeserializedAndDelegated() throws Exception {
        when(service.annuler(any())).thenReturn(Resultat.LIBERE);

        listener.onMessage(message(ReservationMessagingConfig.RK_CANCELLED, CANCELLED_JSON));

        verify(service).annuler(new ReservationCancelledEvent(EVENT, Instant.parse("2030-01-01T10:00:00Z"),
                RESERVATION, TRIP, 2, "x"));
    }

    @Test
    void eventsRoundTripThroughJson() throws Exception {
        ReservationCancelledEvent e = new ReservationCancelledEvent(EVENT, Instant.parse("2030-01-01T10:00:00Z"),
                RESERVATION, TRIP, 2, "motif");
        String json = mapper.writeValueAsString(e);

        assertThat(json).contains("\"occurredAt\":\"2030-01-01T10:00:00Z\"");
        assertThat(mapper.readValue(json, ReservationCancelledEvent.class)).isEqualTo(e);
    }

    @Test
    void unknownRoutingKey_andMalformedBody_failLoudly() {
        assertThatThrownBy(() -> listener.onMessage(message("reservation.other", CONFIRMED_JSON)))
                .isInstanceOf(EvenementReservationRejeteException.class);
        assertThatThrownBy(() -> listener.onMessage(message(ReservationMessagingConfig.RK_CONFIRMED, "{not json")))
                .isInstanceOf(java.io.IOException.class);
        verifyNoInteractions(service);
    }

    @Test
    void lateConfirmation_isNotAcknowledged() {
        when(service.confirmer(any())).thenReturn(Resultat.REJETE_TARDIF);

        assertThatThrownBy(() -> listener.onMessage(message(ReservationMessagingConfig.RK_CONFIRMED, CONFIRMED_JSON)))
                .isInstanceOf(EvenementReservationRejeteException.class);
    }

    @Test
    void processingFailure_propagatesSoTheContainerRetriesAndDeadLetters() {
        when(service.confirmer(any())).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> listener.onMessage(message(ReservationMessagingConfig.RK_CONFIRMED, CONFIRMED_JSON)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void uniqueViolation_isAckedOnlyWhenTheDuplicateWasCommitted() throws Exception {
        when(service.confirmer(any())).thenThrow(new DataIntegrityViolationException("dup"));
        when(service.dejaTraite(EVENT)).thenReturn(true);
        listener.onMessage(message(ReservationMessagingConfig.RK_CONFIRMED, CONFIRMED_JSON)); // no exception

        when(service.dejaTraite(EVENT)).thenReturn(false);
        assertThatThrownBy(() -> listener.onMessage(message(ReservationMessagingConfig.RK_CONFIRMED, CONFIRMED_JSON)))
                .isInstanceOf(DataIntegrityViolationException.class);
        verify(service, never()).annuler(any());
    }

    @Test
    void topology_isDurableWithExplicitDeadLetterRouting() {
        ReservationMessagingConfig c = new ReservationMessagingConfig();
        var queue = c.reservationsQueue();
        var exchange = c.campRideEventsExchange();
        Binding confirmed = c.reservationConfirmedBinding(queue, exchange);
        Binding cancelled = c.reservationCancelledBinding(queue, exchange);
        Binding dead = c.reservationsDeadLetterBinding(c.reservationsDeadLetterQueue(), c.campRideDeadLetterExchange());

        assertThat(exchange.getName()).isEqualTo("campride.events");
        assertThat(exchange.getType()).isEqualTo("topic");
        assertThat(exchange.isDurable()).isTrue();
        assertThat(queue.getName()).isEqualTo("carpooling.reservations");
        assertThat(queue.isDurable()).isTrue();
        assertThat(queue.getArguments()).containsEntry("x-dead-letter-exchange", "campride.dlx")
                .containsEntry("x-dead-letter-routing-key", ReservationMessagingConfig.DLQ_ROUTING_KEY);
        assertThat(confirmed.getRoutingKey()).isEqualTo("reservation.confirmed");
        assertThat(cancelled.getRoutingKey()).isEqualTo("reservation.cancelled");
        assertThat(c.campRideDeadLetterExchange().getName()).isEqualTo("campride.dlx");
        assertThat(c.reservationsDeadLetterQueue().getName()).isEqualTo("carpooling.reservations.dlq");
        assertThat(c.reservationsDeadLetterQueue().isDurable()).isTrue();
        assertThat(dead.getRoutingKey()).isEqualTo(ReservationMessagingConfig.DLQ_ROUTING_KEY);
        assertThat(dead.getExchange()).isEqualTo("campride.dlx");
        assertThat(dead.getDestination()).isEqualTo("carpooling.reservations.dlq");
    }
}
