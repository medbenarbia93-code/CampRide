package tn.esprit.campride.equipment.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * At-least-once publication: an event is marked published only once the broker confirmed it and routed it; consumers
 * deduplicate on eventId. After a failure the later events of the same need wait, so their order is kept.
 */
@Component
public class PublicateurEvenements {

    static final String EXCHANGE = "campride.events";
    private static final Logger log = LoggerFactory.getLogger(PublicateurEvenements.class);

    private final EvenementSortantRepository outbox;
    private final RabbitTemplate rabbit;
    private final Clock horloge;
    private final boolean actif;

    public PublicateurEvenements(EvenementSortantRepository outbox, RabbitTemplate rabbit, Clock horloge,
                                 @Value("${equipment.outbox.publisher.enabled:true}") boolean actif) {
        this.outbox = outbox;
        this.rabbit = rabbit;
        this.horloge = horloge;
        this.actif = actif;
    }

    @Bean
    static TopicExchange campRideEvents() {
        return new TopicExchange(EXCHANGE, true, false);
    }

    @Scheduled(fixedDelayString = "${equipment.outbox.publisher.fixed-delay:PT5S}")
    public void publier() {
        if (actif) {
            publierEnAttente();
        }
    }

    void publierEnAttente() {
        Set<UUID> bloquees = new HashSet<>();
        for (EvenementSortant e : outbox.findTop100ByPublishedAtIsNullOrderById()) {
            if (bloquees.contains(e.getAggregateId())) {
                continue;
            }
            if (envoyer(e)) {
                e.publie(LocalDateTime.now(horloge));
                outbox.save(e);
            } else {
                bloquees.add(e.getAggregateId());
            }
        }
    }

    private boolean envoyer(EvenementSortant e) {
        Message message = MessageBuilder.withBody(e.getPayload().getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setContentEncoding(StandardCharsets.UTF_8.name())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setMessageId(e.getEventId().toString())
                .build();
        CorrelationData correlation = new CorrelationData(e.getEventId().toString());
        try {
            rabbit.send(EXCHANGE, e.getRoutingKey(), message, correlation);
            CorrelationData.Confirm confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
            if (confirm.isAck() && correlation.getReturned() == null) {
                return true;
            }
            log.warn("Event {} ({}) not accepted by the broker or not routable", e.getEventId(), e.getRoutingKey());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.warn("Event {} not published: {}", e.getEventId(), ex.getClass().getSimpleName());
        }
        return false;
    }
}
