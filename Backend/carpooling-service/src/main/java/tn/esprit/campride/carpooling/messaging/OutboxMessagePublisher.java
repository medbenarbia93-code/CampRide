package tn.esprit.campride.carpooling.messaging;

import tn.esprit.campride.carpooling.service.OutboxService.MessageSortant;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sends one stored event as a persistent JSON message, mandatory, with a correlated confirm. Success means
 * a positive broker confirmation and no returned (unroutable) message; anything else throws. Never call
 * this inside a database transaction.
 */
@Component
public class OutboxMessagePublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxMessagePublisher.class);

    public static class PublicationException extends Exception {
        public PublicationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final RabbitTemplate rabbitTemplate;
    private final Duration confirmTimeout;

    public OutboxMessagePublisher(RabbitTemplate rabbitTemplate,
                                  @Value("${carpooling.outbox.confirm-timeout:PT5S}") Duration confirmTimeout) {
        this.rabbitTemplate = rabbitTemplate;
        this.confirmTimeout = confirmTimeout;
        rabbitTemplate.setMandatory(true);
        // a returns callback is required for the template to attach the returned message to CorrelationData
        rabbitTemplate.setReturnsCallback(r -> log.warn("Message non routable : {} / {} ({})",
                r.getExchange(), r.getRoutingKey(), r.getReplyText()));
    }

    public void publier(MessageSortant m) throws PublicationException {
        Message message = MessageBuilder.withBody(m.payload().getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setContentEncoding(StandardCharsets.UTF_8.name())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setMessageId(m.eventId().toString()) // stable across retries
                .setType(m.eventType())
                .build();
        CorrelationData correlation = new CorrelationData(m.eventId().toString());
        try {
            rabbitTemplate.send(ReservationMessagingConfig.EXCHANGE, m.routingKey(), message, correlation);
            CorrelationData.Confirm confirm = correlation.getFuture()
                    .get(confirmTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (correlation.getReturned() != null) {
                throw new PublicationException("Message non routable : "
                        + correlation.getReturned().getReplyText(), null);
            }
            if (!confirm.isAck()) {
                throw new PublicationException("Confirmation negative du broker : " + confirm.getReason(), null);
            }
        } catch (TimeoutException e) {
            throw new PublicationException("Confirmation du broker non recue dans " + confirmTimeout, e);
        } catch (ExecutionException e) {
            throw new PublicationException("Echec de confirmation : " + e.getCause(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PublicationException("Publication interrompue", e);
        } catch (AmqpException e) {
            throw new PublicationException("Broker indisponible : " + e.getMessage(), e);
        }
    }
}
