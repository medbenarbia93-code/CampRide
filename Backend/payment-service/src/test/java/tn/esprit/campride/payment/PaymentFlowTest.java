package tn.esprit.campride.payment;

import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.payment.service.PaiementService;
import tn.esprit.campride.payment.dto.RemboursementRequest;
import tn.esprit.campride.payment.entity.StatutPaiement;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.cloud.config.enabled=false","eureka.client.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:payment;MODE=MySQL","spring.rabbitmq.listener.simple.auto-startup=false"})
@Transactional
class PaymentFlowTest {
    @MockBean JwtDecoder decoder;
    @Autowired PaymentFlow flow;
    @Autowired PaiementService payments;
    @Autowired JdbcTemplate db;
    String reservation=UUID.randomUUID().toString();
    ObjectNode event=new ObjectMapper().createObjectNode().put("eventId",UUID.randomUUID().toString())
            .put("userId",UUID.randomUUID().toString()).put("tripId",UUID.randomUUID().toString())
            .put("reservationId",reservation);

    void charge(Instant expiry) {
        event.putObject("data").put("montant",40).put("devise","TND").put("expireAt",expiry.toString());
        flow.receive("payment.requested",event);
    }

    void cancel() {
        event.put("eventId",UUID.randomUUID().toString());
        flow.receive("reservation.cancelled",event);
    }

    @Test void refundOutstandingBalanceOnce() {
        charge(Instant.now().plusSeconds(900));
        charge(Instant.now().plusSeconds(900));
        var payment=payments.getPaiementsByReservation(reservation).get(0);
        payments.creerRemboursement(payment.getId(),new RemboursementRequest(BigDecimal.TEN,"Partial"));
        cancel();
        cancel();
        var result=payments.getPaiementById(payment.getId()).orElseThrow();
        assertEquals(StatutPaiement.REMBOURSE,result.getStatut());
        assertEquals(2,result.getRemboursements().size());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM payment_outbox",Integer.class));
    }

    @Test void expired() {
        charge(Instant.EPOCH);
        cancel();
        assertEquals(StatutPaiement.ECHOUE,payments.getPaiementsByReservation(reservation).get(0).getStatut());
        assertEquals("payment.failed",db.queryForObject("SELECT routing_key FROM payment_outbox",String.class));
    }

    @Test void cancelledFirst() {
        cancel();
        event.put("eventId",UUID.randomUUID().toString());
        charge(Instant.now().plusSeconds(900));
        assertTrue(payments.getPaiementsByReservation(reservation).isEmpty());
    }
}
