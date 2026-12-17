package tn.esprit.campride.communication.messaging;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tn.esprit.campride.communication.config.RabbitConfig;

/**
 * Point d'entrée RabbitMQ. Si le traitement lève une exception, Spring AMQP retente (3 tentatives,
 * cf. application.yml) puis rejette le message vers la dead-letter queue.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CampRideEventListener {

    private final EventProcessor processor;

    @RabbitListener(queues = RabbitConfig.QUEUE)
    public void onEvent(EventEnvelope event,
                        @Header(AmqpHeaders.RECEIVED_ROUTING_KEY) String routingKey) {
        if (event == null || event.eventId() == null) {
            throw new AmqpRejectAndDontRequeueException("Événement sans eventId : rejeté");
        }
        log.debug("Événement reçu {} ({})", event.eventId(), routingKey);
        processor.process(event, routingKey);
    }
}
