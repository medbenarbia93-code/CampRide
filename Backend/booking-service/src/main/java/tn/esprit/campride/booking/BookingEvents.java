package tn.esprit.campride.booking;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
class BookingEvents {
    private final Bookings bookings;
    private final RabbitTemplate rabbit;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    BookingEvents(Bookings bookings, RabbitTemplate rabbit, JdbcTemplate db, ObjectMapper mapper) {
        this.bookings = bookings;
        this.rabbit = rabbit;
        this.db = db;
        this.mapper = mapper;
    }

    @Bean Declarables topology() {
        var events = new TopicExchange("campride.events");
        var dead = new DirectExchange("campride.dlx");
        var dlq = new Queue("booking.events.dlq");
        var queue = QueueBuilder.durable("booking.events").deadLetterExchange(dead.getName())
                .deadLetterRoutingKey("booking.events.dead").build();
        return new Declarables(events,dead,dlq,queue,
                BindingBuilder.bind(dlq).to(dead).with("booking.events.dead"),
                BindingBuilder.bind(queue).to(events).with("ride.cancelled"),
                BindingBuilder.bind(queue).to(events).with("seat.rejected"),
                BindingBuilder.bind(queue).to(events).with("payment.succeeded"),
                BindingBuilder.bind(queue).to(events).with("payment.failed"));
    }

    @RabbitListener(queues="booking.events")
    void receive(Message m) throws Exception {
        bookings.receive(m.getMessageProperties().getReceivedRoutingKey(),mapper.readTree(m.getBody()));
    }

    @Scheduled(fixedDelay=5000)
    void expire() { bookings.expire(); }

    record Pending(String id, String key, byte[] payload) {}

    @Scheduled(fixedDelay=1000)
    void dispatch() throws Exception {
        var rows = db.query("SELECT event_id,routing_key,payload FROM booking_outbox WHERE retry_at<=CURRENT_TIMESTAMP ORDER BY seq LIMIT 50",
                (rs,i) -> new Pending(rs.getString(1),rs.getString(2),rs.getBytes(3)));
        for (var row : rows) {
            var msg = MessageBuilder.withBody(row.payload()).setContentType("application/json")
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT).setMessageId(row.id()).build();
            var confirmation = new CorrelationData();
            rabbit.send("campride.events",row.key(),msg,confirmation);
            if (!confirmation.getFuture().get(5,TimeUnit.SECONDS).isAck() || confirmation.getReturned()!=null) {
                // A missing binding must not starve unrelated deliveries or compensation.
                db.update("UPDATE booking_outbox SET retry_at=? WHERE event_id=?",
                        java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(10)),row.id());
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Unrouted event {} retained for retry",row.key());
                continue;
            }
            db.update("DELETE FROM booking_outbox WHERE event_id=?",row.id());
        }
    }
}
