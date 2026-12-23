package tn.esprit.campride.booking;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static tn.esprit.campride.booking.Bookings.State.*;

class BookingsTest {
    final UUID key=UUID.randomUUID(), trip=UUID.randomUUID();
    final String user=UUID.randomUUID().toString();
    final ObjectMapper mapper=new ObjectMapper();
    final Seats seats=mock(Seats.class);
    final Clock clock=mock(Clock.class);
    JdbcTemplate db;
    Bookings service;
    Bookings.Reservation r;

    @BeforeEach void start() {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:"+key+";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__reservations.sql"),
                new ClassPathResource("db/migration/V2__delivery.sql")).execute(ds);
        db = new JdbcTemplate(ds);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(Instant.EPOCH);
        when(seats.block(eq(trip),any())).thenReturn(new Seats.Hold(UUID.randomUUID(),
                LocalDateTime.ofInstant(Instant.EPOCH,ZoneOffset.UTC).plusMinutes(15), BigDecimal.TEN));
        service = new Bookings(db,seats,new TransactionTemplate(new DataSourceTransactionManager(ds)),clock,mapper);
        r=service.create(user,key,trip,2).reservation();
    }

    @Test void replay() {
        assertFalse(service.create(user,key,trip,2).created());
        assertThrows(ResponseStatusException.class,()->service.create(user,key,trip,3));
        verify(seats,times(1)).block(eq(trip),any());
        assertEquals(1,service.history(r.id(),user).size());
    }

    @Test void owner() {
        assertThrows(ResponseStatusException.class,()->service.cancel(r.id(),"other"));
        assertEquals(EN_ATTENTE_PAIEMENT,service.list(user).get(0).statut());
    }

    void pay(String key) throws Exception {
        var json=mapper.readTree(db.queryForObject("SELECT payload FROM booking_outbox WHERE routing_key='payment.requested'",String.class));
        service.receive(key,json);
        service.receive(key,json);
    }

    @Test void successAndCancellation() throws Exception {
        pay("payment.succeeded");
        assertEquals(CONFIRMEE,service.owned(r.id(),user).statut());
        service.cancel(r.id(),user);
        service.cancel(r.id(),user);
        assertEquals(ANNULEE,service.owned(r.id(),user).statut());
        assertEquals(3,service.history(r.id(),user).size());
        assertEquals(3,db.queryForObject("SELECT count(*) FROM booking_outbox",Integer.class));
    }

    @Test void failure() throws Exception {
        pay("payment.failed");
        assertEquals(ANNULEE,service.owned(r.id(),user).statut());
    }

    @Test void lateSuccess() throws Exception {
        when(clock.instant()).thenReturn(Instant.EPOCH.plusSeconds(900));
        pay("payment.succeeded");
        assertEquals(EXPIREE,service.owned(r.id(),user).statut());
    }

    @Test void expiration() {
        when(clock.instant()).thenReturn(Instant.EPOCH.plusSeconds(901));
        service.expire();
        service.expire();
        assertEquals(EXPIREE,service.owned(r.id(),user).statut());
        assertEquals(2,service.history(r.id(),user).size());
    }

    @Test void rejectedSeatCancelsThePaidReservationOnce() throws Exception {
        pay("payment.succeeded");
        for (int i=0;i<2;i++) // two distinct refusals: only the first one changes anything
            service.receive("seat.rejected",mapper.createObjectNode().put("eventId",UUID.randomUUID().toString())
                    .put("reservationId",r.id()).put("tripId",trip.toString()));
        assertEquals(ANNULEE,service.owned(r.id(),user).statut());
        assertEquals("PLACE_NON_CONFIRMEE",service.history(r.id(),user).stream()
                .filter(c -> c.nouveauStatut()==ANNULEE).findFirst().orElseThrow().motif());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM booking_outbox WHERE routing_key='reservation.cancelled'",Integer.class));
    }

    @Test void cancelledTrip() {
        service.receive("ride.cancelled",mapper.createObjectNode().put("tripId",trip.toString())
                .put("eventId",UUID.randomUUID().toString()));
        assertEquals(ANNULEE,service.owned(r.id(),user).statut());
        assertThrows(ResponseStatusException.class,()->service.create(user,UUID.randomUUID(),trip,2));
    }
}
