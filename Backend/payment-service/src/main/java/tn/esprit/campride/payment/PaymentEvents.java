package tn.esprit.campride.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

@org.springframework.scheduling.annotation.EnableScheduling
@Configuration
class PaymentEvents {
    private final PaymentFlow flow;
    private final RabbitTemplate rabbit;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    PaymentEvents(PaymentFlow flow, RabbitTemplate rabbit, JdbcTemplate db, ObjectMapper mapper) {
        this.flow = flow;
        this.rabbit = rabbit;
        this.db = db;
        this.mapper = mapper;
    }

    @Bean Declarables topology() {
        var events = new TopicExchange("campride.events");
        var dead = new DirectExchange("campride.dlx");
        var dlq = new Queue("payment.events.dlq");
        var queue = QueueBuilder.durable("payment.events").deadLetterExchange(dead.getName())
                .deadLetterRoutingKey("payment.events.dead").build();
        return new Declarables(events,dead,dlq,queue,
                BindingBuilder.bind(dlq).to(dead).with("payment.events.dead"),

                BindingBuilder.bind(queue).to(events).with("payment.requested"),
                BindingBuilder.bind(queue).to(events).with("reservation.cancelled"));
    }

    @RabbitListener(queues="payment.events")
    void receive(Message m) throws Exception {
        flow.receive(m.getMessageProperties().getReceivedRoutingKey(),mapper.readTree(m.getBody()));
    }


    record Pending(String id, String key, byte[] payload) {}

    @Scheduled(fixedDelay=1000)
    void dispatch() throws Exception {
        var rows = db.query("SELECT event_id,routing_key,payload FROM payment_outbox WHERE retry_at<=CURRENT_TIMESTAMP ORDER BY seq LIMIT 50",
                (rs,i) -> new Pending(rs.getString(1),rs.getString(2),rs.getBytes(3)));
        for (var row : rows) {
            var msg = MessageBuilder.withBody(row.payload()).setContentType("application/json")
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT).setMessageId(row.id()).build();
            var confirmation = new CorrelationData();
            rabbit.send("campride.events",row.key(),msg,confirmation);
            if (!confirmation.getFuture().get(5,TimeUnit.SECONDS).isAck() || confirmation.getReturned()!=null) {
                // A missing binding must not starve unrelated deliveries or compensation.
                db.update("UPDATE payment_outbox SET retry_at=? WHERE event_id=?",
                        java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(10)),row.id());
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Unrouted event {} retained for retry",row.key());
                continue;
            }
            db.update("DELETE FROM payment_outbox WHERE event_id=?",row.id());
        }
    }
}
