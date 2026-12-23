package tn.esprit.campride.communication.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Topologie RabbitMQ du Communication Service : une file durable liée à l'exchange topic commun
 * (une clé de routage par événement consommé) + dead-letter queue.
 * L'exchange "campride.events" et les clés ci-dessous sont à valider avec les autres membres.
 */
@Configuration
public class RabbitConfig {

    public static final String EXCHANGE = "campride.events";
    public static final String QUEUE = "communication.events";
    public static final String DLX = "campride.events.dlx";
    public static final String DLQ = "communication.events.dlq";

    /** Les 11 événements de la slide 17 et refund.completed (contracts/CONTRACTS.md). */
    public static final List<String> ROUTING_KEYS = List.of(
            "ride.published", "ride.cancelled",
            "reservation.confirmed", "reservation.cancelled",
            "payment.succeeded", "payment.failed",
            "outing.created", "outing.changed",
            "participant.joined", "participant.left",
            "contribution.updated", "refund.completed");

    @Bean
    TopicExchange eventsExchange() {
        return new TopicExchange(EXCHANGE, true, false);
    }

    @Bean
    DirectExchange deadLetterExchange() {
        return new DirectExchange(DLX, true, false);
    }

    @Bean
    Queue communicationQueue() {
        return QueueBuilder.durable(QUEUE)
                .deadLetterExchange(DLX)
                .deadLetterRoutingKey(DLQ)
                .build();
    }

    @Bean
    Queue communicationDeadLetterQueue() {
        return QueueBuilder.durable(DLQ).build();
    }

    @Bean
    Declarables communicationBindings(TopicExchange eventsExchange, DirectExchange deadLetterExchange,
                                      Queue communicationQueue, Queue communicationDeadLetterQueue) {
        Binding[] bindings = ROUTING_KEYS.stream()
                .map(key -> BindingBuilder.bind(communicationQueue).to(eventsExchange).with(key))
                .toArray(Binding[]::new);
        List<Binding> all = new ArrayList<>(Arrays.asList(bindings));
        all.add(BindingBuilder.bind(communicationDeadLetterQueue).to(deadLetterExchange).with(DLQ));
        return new Declarables(all);
    }

    @Bean
    MessageConverter jsonMessageConverter(ObjectMapper objectMapper) {
        return new Jackson2JsonMessageConverter(objectMapper);
    }
}
