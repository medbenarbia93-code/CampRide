package tn.esprit.campride.booking;

import java.math.BigDecimal;
import java.sql.*;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.cloud.config.enabled=false","eureka.client.enabled=false",
        "spring.security.oauth2.client.registration.seats.client-secret=test-only"})
class FinanceJourneyIT {
    @MockBean JwtDecoder decoder;
    @MockBean Seats seats;
    @Autowired Bookings bookings;

    @Test void reserveChargeConfirmCancelRefund() throws Exception {
        String user=UUID.randomUUID().toString();
        when(seats.block(any(),any())).thenReturn(new Seats.Hold(UUID.randomUUID(),
                LocalDateTime.now(ZoneOffset.UTC).plusMinutes(15),BigDecimal.TEN));
        var r=bookings.create(user,UUID.randomUUID(),UUID.randomUUID(),1).reservation();
        try (Connection db=DriverManager.getConnection(System.getenv("PAYMENT_TEST_URL"),
                     System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"))) {
            for (int i=0;i<60 && bookings.owned(r.id(),user).statut()!=Bookings.State.CONFIRMEE;i++)
                Thread.sleep(500);
            assertEquals(Bookings.State.CONFIRMEE,bookings.owned(r.id(),user).statut());
            bookings.cancel(r.id(),user);
            bookings.cancel(r.id(),user);
            try (var q=db.prepareStatement("""
                    SELECT p.statut, count(r.id), sum(r.montant) FROM paiement p
                    JOIN remboursement r ON r.paiement_id=p.id WHERE p.reservation_id=? GROUP BY p.statut
                    """)) {
                q.setString(1,r.id());
                for (int i=0;i<60;i++) {
                    try (var rows=q.executeQuery()) {
                        if (rows.next()) {
                            assertEquals("REMBOURSE",rows.getString(1));
                            assertEquals(1,rows.getInt(2));
                            assertEquals(0,BigDecimal.TEN.compareTo(rows.getBigDecimal(3)));
                            return;
                        }
                    }
                    Thread.sleep(500);
                }
                fail("No refund received");
            }
        }
    }
}
