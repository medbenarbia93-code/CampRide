package tn.esprit.campride.carpooling.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Durable topology for reservation events. Declarations are sent to the broker only when a connection is
 * opened (RabbitAdmin), so nothing here needs a live broker at startup. Retry (3 attempts) and
 * no-requeue-on-failure are configured in application.yml, so exhausted messages are dead-lettered.
 */
@Configuration
public class ReservationMessagingConfig {

    public static final String EXCHANGE = "campride.events";
    public static final String QUEUE = "carpooling.reservations";
    public static final String RK_CONFIRMED = "reservation.confirmed";
    public static final String RK_CANCELLED = "reservation.cancelled";
    public static final String DLX = "campride.dlx";
    public static final String DLQ = "carpooling.reservations.dlq";
    public static final String DLQ_ROUTING_KEY = "carpooling.reservations.dead";

    @Bean
    TopicExchange campRideEventsExchange() {
        return new TopicExchange(EXCHANGE, true, false);
    }

    @Bean
    DirectExchange campRideDeadLetterExchange() {
        return new DirectExchange(DLX, true, false);
    }

    @Bean
    Queue reservationsQueue() {
        return QueueBuilder.durable(QUEUE)
                .withArguments(Map.of("x-dead-letter-exchange", DLX, "x-dead-letter-routing-key", DLQ_ROUTING_KEY))
                .build();
    }

    @Bean
    Queue reservationsDeadLetterQueue() {
        return QueueBuilder.durable(DLQ).build();
    }

    @Bean
    Binding reservationConfirmedBinding(Queue reservationsQueue, TopicExchange campRideEventsExchange) {
        return BindingBuilder.bind(reservationsQueue).to(campRideEventsExchange).with(RK_CONFIRMED);
    }

    @Bean
    Binding reservationCancelledBinding(Queue reservationsQueue, TopicExchange campRideEventsExchange) {
        return BindingBuilder.bind(reservationsQueue).to(campRideEventsExchange).with(RK_CANCELLED);
    }

    @Bean
    Binding reservationsDeadLetterBinding(Queue reservationsDeadLetterQueue,
                                          DirectExchange campRideDeadLetterExchange) {
        return BindingBuilder.bind(reservationsDeadLetterQueue).to(campRideDeadLetterExchange)
                .with(DLQ_ROUTING_KEY);
    }

    /** JSON converter built on the application's ObjectMapper (Instant as ISO-8601, unknown fields ignored). */
    @Bean
    MessageConverter jsonMessageConverter(ObjectMapper objectMapper) {
        return new Jackson2JsonMessageConverter(objectMapper);
    }
}
