package tn.esprit.campride.carpooling.mysql;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/**
 * The only mocked boundary of the outbox tests: RabbitTemplate.send. Everything above it (OutboxMessagePublisher's
 * confirm / return / timeout handling, the scheduler, the services, the repositories) is production code. The broker
 * is shared by every application instance of a test and records, in order, what it accepted (ack'ed).
 */
final class FakeBroker {

    enum Outcome { ACK, NACK, RETURNED, THROW, TIMEOUT }

    record Delivery(String instance, UUID eventId, String routingKey, String type) {
    }

    /** Messages the broker accepted, in acceptance order. */
    final List<Delivery> accepted = Collections.synchronizedList(new ArrayList<>());
    /** Every send attempt, in arrival order, whatever its outcome. */
    final List<Delivery> attempts = Collections.synchronizedList(new ArrayList<>());

    volatile Function<Delivery, Outcome> script = d -> Outcome.ACK;
    /** Runs on the publishing thread after the message arrived and before its outcome: may block (bounded). */
    volatile Consumer<Delivery> beforeOutcome = d -> { };

    void reset() {
        accepted.clear();
        attempts.clear();
        script = d -> Outcome.ACK;
        beforeOutcome = d -> { };
    }

    List<Delivery> acceptedFor(UUID eventId) {
        synchronized (accepted) {
            return accepted.stream().filter(d -> d.eventId().equals(eventId)).toList();
        }
    }

    List<Delivery> attemptsFor(UUID eventId) {
        synchronized (attempts) {
            return attempts.stream().filter(d -> d.eventId().equals(eventId)).toList();
        }
    }

    RabbitTemplate template(String instance) {
        RabbitTemplate template = mock(RabbitTemplate.class, withSettings().stubOnly());
        doAnswer(invocation -> {
            String exchange = invocation.getArgument(0);
            String routingKey = invocation.getArgument(1);
            Message message = invocation.getArgument(2);
            CorrelationData correlation = invocation.getArgument(3);
            Delivery d = new Delivery(instance, UUID.fromString(message.getMessageProperties().getMessageId()),
                    routingKey, message.getMessageProperties().getType());
            attempts.add(d);
            beforeOutcome.accept(d);
            switch (script.apply(d)) {
                case ACK -> {
                    accepted.add(d);
                    correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
                }
                case NACK -> correlation.getFuture().complete(new CorrelationData.Confirm(false, "nack-test"));
                case RETURNED -> {
                    correlation.setReturned(new ReturnedMessage(message, 312, "NO_ROUTE", exchange, routingKey));
                    correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
                }
                case THROW -> throw new AmqpConnectException(new IOException("broker down (test)"));
                case TIMEOUT -> { /* no confirmation ever arrives */ }
            }
            return null;
        }).when(template).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        return template;
    }
}
