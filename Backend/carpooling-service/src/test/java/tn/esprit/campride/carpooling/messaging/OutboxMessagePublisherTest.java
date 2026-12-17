package tn.esprit.campride.carpooling.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import tn.esprit.campride.carpooling.messaging.OutboxMessagePublisher.PublicationException;
import tn.esprit.campride.carpooling.service.OutboxService.MessageSortant;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.connection.CorrelationData.Confirm;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/** Broker interactions are simulated on a mocked RabbitTemplate: fully deterministic, no broker. */
class OutboxMessagePublisherTest {

    RabbitTemplate template = mock(RabbitTemplate.class);
    OutboxMessagePublisher publisher;
    MessageSortant event = new MessageSortant(1L, UUID.randomUUID(), "RidePublished", "ride.published",
            "{\"tripId\":\"x\"}", 1);

    @BeforeEach
    void setUp() {
        publisher = new OutboxMessagePublisher(template, Duration.ofMillis(100));
    }

    private void brokerAnswers(Consumer<CorrelationData> behaviour) {
        doAnswer(inv -> {
            behaviour.accept(inv.getArgument(3));
            return null;
        }).when(template).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
    }

    @Test
    void positiveConfirmation_publishesPersistentJsonMandatoryMessage() throws Exception {
        brokerAnswers(cd -> cd.getFuture().complete(new Confirm(true, null)));

        publisher.publier(event);

        ArgumentCaptor<Message> sent = ArgumentCaptor.forClass(Message.class);
        ArgumentCaptor<CorrelationData> correlation = ArgumentCaptor.forClass(CorrelationData.class);
        verify(template).send(eq("campride.events"), eq("ride.published"), sent.capture(), correlation.capture());
        MessageProperties p = sent.getValue().getMessageProperties();
        assertThat(p.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(p.getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
        assertThat(p.getMessageId()).isEqualTo(event.eventId().toString());
        assertThat(p.getType()).isEqualTo("RidePublished");
        assertThat(new String(sent.getValue().getBody())).isEqualTo(event.payload());
        assertThat(correlation.getValue().getId()).isEqualTo(event.eventId().toString());
        verify(template).setMandatory(true);
    }

    @Test
    void negativeConfirmation_isAFailure() {
        brokerAnswers(cd -> cd.getFuture().complete(new Confirm(false, "queue full")));

        assertThatThrownBy(() -> publisher.publier(event)).isInstanceOf(PublicationException.class)
                .hasMessageContaining("negative").hasMessageContaining("queue full");
    }

    @Test
    void missingConfirmation_timesOut() {
        brokerAnswers(cd -> { /* broker never answers */ });

        assertThatThrownBy(() -> publisher.publier(event)).isInstanceOf(PublicationException.class)
                .hasMessageContaining("non recue");
    }

    @Test
    void unroutableReturnedMessage_isAFailureEvenWhenConfirmed() {
        brokerAnswers(cd -> {
            cd.setReturned(new ReturnedMessage(new Message(new byte[0]), 312, "NO_ROUTE", "campride.events",
                    "ride.published"));
            cd.getFuture().complete(new Confirm(true, null));
        });

        assertThatThrownBy(() -> publisher.publier(event)).isInstanceOf(PublicationException.class)
                .hasMessageContaining("non routable");
    }

    @Test
    void brokerUnavailable_isAFailure() {
        doThrow(new AmqpConnectException(new java.net.ConnectException("refused"))).when(template)
                .send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));

        assertThatThrownBy(() -> publisher.publier(event)).isInstanceOf(PublicationException.class)
                .hasMessageContaining("indisponible");
    }

    @Test
    void failedFutureAndInterruption_areFailures() {
        brokerAnswers(cd -> cd.getFuture().completeExceptionally(new IllegalStateException("channel closed")));
        assertThatThrownBy(() -> publisher.publier(event)).isInstanceOf(PublicationException.class);

        brokerAnswers(cd -> { });
        Thread.currentThread().interrupt();
        assertThatThrownBy(() -> publisher.publier(event)).isInstanceOf(PublicationException.class);
        assertThat(Thread.interrupted()).isTrue(); // flag preserved, cleared here for the next test
    }
}
