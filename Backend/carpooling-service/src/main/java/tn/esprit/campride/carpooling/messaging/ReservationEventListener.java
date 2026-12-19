package tn.esprit.campride.carpooling.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import tn.esprit.campride.carpooling.exception.EvenementReservationRejeteException;
import tn.esprit.campride.carpooling.service.ReservationEventService;
import tn.esprit.campride.carpooling.service.ReservationEventService.Resultat;

/**
 * Single consumer of the reservations queue (one queue, two routing keys, so one listener keeps ordering
 * simple). The routing key alone selects the event type (only the two below; anything else is rejected); the body is
 * parsed as that local DTO and producer type headers are ignored. Errors are never swallowed: any failure propagates, the container retries (3 attempts) and the
 * message is then dead-lettered. The only handled case is a unique-key collision proven to be a duplicate
 * delivery already committed by a concurrent consumer.
 */
@Component
public class ReservationEventListener {

    private static final Logger log = LoggerFactory.getLogger(ReservationEventListener.class);

    private final ReservationEventService service;
    private final ObjectMapper objectMapper;

    public ReservationEventListener(ReservationEventService service, ObjectMapper objectMapper) {
        this.service = service;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = ReservationMessagingConfig.QUEUE,
            containerFactory = ReservationMessagingConfig.LISTENER_FACTORY)
    public void onMessage(Message message) throws IOException {
        String routingKey = message.getMessageProperties().getReceivedRoutingKey();
        if (ReservationMessagingConfig.RK_CONFIRMED.equals(routingKey)) {
            ReservationConfirmedEvent event = objectMapper.readValue(message.getBody(), ReservationConfirmedEvent.class);
            traiter(event.eventId(), () -> service.confirmer(event));
        } else if (ReservationMessagingConfig.RK_CANCELLED.equals(routingKey)) {
            ReservationCancelledEvent event = objectMapper.readValue(message.getBody(), ReservationCancelledEvent.class);
            traiter(event.eventId(), () -> service.annuler(event));
        } else {
            throw new EvenementReservationRejeteException("Routing key inattendue : " + routingKey);
        }
    }

    private void traiter(UUID eventId, java.util.function.Supplier<Resultat> action) {
        Resultat resultat;
        try {
            resultat = action.get();
        } catch (DataIntegrityViolationException e) {
            // the transaction rolled back; ack only if a concurrent delivery of the same event committed
            if (eventId != null && service.dejaTraite(eventId)) {
                log.info("Evenement {} deja traite par une livraison concurrente", eventId);
                return;
            }
            throw e;
        }
        if (resultat == Resultat.REJETE_TARDIF) {
            // leave the message unacknowledged-as-failure so it is retried then dead-lettered for reconciliation
            throw new EvenementReservationRejeteException(
                    "Evenement " + eventId + " refuse : blocage deja expire ou libere (reconciliation requise)");
        }
        log.info("Evenement {} traite : {}", eventId, resultat);
    }
}
