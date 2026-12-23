package tn.esprit.campride.booking;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.*;

@Service
class Bookings {
    enum State { EN_ATTENTE_PAIEMENT, CONFIRMEE, ANNULEE, EXPIREE }
    record Reservation(String id, String utilisateurId, String trajetId, String blocageId,
                       int nombrePlaces, BigDecimal montantTotal, State statut,
                       LocalDateTime expirationPaiementAt, LocalDateTime createdAt) {}
    record Change(State ancienStatut, State nouveauStatut, String motif, LocalDateTime dateChangement) {}
    record Result(Reservation reservation, boolean created) {}

    private static final RowMapper<Reservation> ROW = new DataClassRowMapper<>(Reservation.class);
    private final JdbcTemplate db;
    private final Seats seats;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ObjectMapper mapper;

    Bookings(JdbcTemplate db, Seats seats, TransactionTemplate tx, Clock clock, ObjectMapper mapper) {
        this.db = db;
        this.seats = seats;
        this.tx = tx;
        this.clock = clock;
        this.mapper = mapper;
    }

    private LocalDateTime now() { return LocalDateTime.now(clock); }

    private Optional<Reservation> find(String id, boolean lock) {
        return db.query("SELECT * FROM reservation WHERE id=?" + (lock ? " FOR UPDATE" : ""), ROW, id)
                .stream().findFirst();
    }

    Reservation owned(String id, String user) {
        return find(id, false).filter(r -> r.utilisateurId.equals(user))
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    List<Reservation> list(String user) {
        return db.query("SELECT * FROM reservation WHERE utilisateur_id=? ORDER BY created_at DESC", ROW, user);
    }

    List<Change> history(String id, String user) {
        owned(id, user);
        return db.query("SELECT * FROM historique_reservation WHERE reservation_id=? ORDER BY date_changement, ancien_statut",
                new DataClassRowMapper<>(Change.class), id);
    }

    private Result replay(Reservation r, UUID trip, int count) {
        if (!r.trajetId.equals(trip.toString()) || r.nombrePlaces != count)
            throw new ResponseStatusException(CONFLICT);
        return new Result(r, false);
    }

    Result create(String user, UUID key, UUID trip, int count) {
        UUID id = UUID.nameUUIDFromBytes((user + "/" + key).getBytes(StandardCharsets.UTF_8));
        var existing = find(id.toString(), false);
        if (existing.isPresent()) return replay(existing.get(), trip, count);
        // Never hold a database connection during the remote call. Retries reuse the same hold.
        Seats.Hold hold;
        try {
            hold = seats.block(trip, new Seats.Request(id, count));
        } catch (feign.FeignException e) {
            throw new ResponseStatusException(switch (e.status()) {
                case 404 -> NOT_FOUND;
                case 409 -> CONFLICT;
                case 400 -> BAD_REQUEST;
                default -> SERVICE_UNAVAILABLE;
            });
        } catch (RuntimeException e) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
        }
        if (hold == null || hold.blocageId() == null || hold.expireAt() == null ||
                hold.prixTotal() == null || hold.prixTotal().signum() < 0)
            throw new ResponseStatusException(BAD_GATEWAY);
        try {
            return tx.execute(status -> {
                lockTrip(trip.toString());
                if (!hold.expireAt().isAfter(now()) || Boolean.TRUE.equals(db.queryForObject(
                        "SELECT cancelled FROM booking_trip_state WHERE trip_id=?", Boolean.class, trip.toString())))
                    throw new ResponseStatusException(CONFLICT);
                db.update("""
                    INSERT INTO reservation(id,utilisateur_id,trajet_id,blocage_id,nombre_places,montant_total,
                    statut,expiration_paiement_at,created_at) VALUES (?,?,?,?,?,?,'EN_ATTENTE_PAIEMENT',?,?)
                    """, id.toString(), user, trip.toString(), hold.blocageId().toString(), count,
                        hold.prixTotal(), hold.expireAt(), now());
                var r = find(id.toString(), false).orElseThrow();
                recordChange(r, null, r.statut, "CREATION", "payment.requested", "PaymentRequested");
                return new Result(r, true);
            });
        } catch (DuplicateKeyException e) {
            return replay(owned(id.toString(), user), trip, count);
        }
    }

    private void lockTrip(String trip) {
        db.update("INSERT INTO booking_trip_state VALUES (?,false) ON DUPLICATE KEY UPDATE trip_id=?", trip, trip);
    }

    private void recordChange(Reservation r, State from, State to, String reason, String key, String type) {
        db.update("""
            INSERT INTO historique_reservation(id,reservation_id,ancien_statut,nouveau_statut,motif,date_changement)
            VALUES (?,?,?,?,?,?)
            """, UUID.randomUUID().toString(), r.id, from == null ? null : from.name(), to.name(), reason, now());
        String event = UUID.randomUUID().toString();
        var json = mapper.createObjectNode().put("eventId", event).put("eventType", type)
                .put("occurredAt", clock.instant().toString()).put("reservationId", r.id)
                .put("tripId", r.trajetId).put("userId", r.utilisateurId)
                .put("nombrePlaces", r.nombrePlaces).put("motif", reason);
        json.putArray("recipients").add(r.utilisateurId);
        json.putObject("data").put("montant", r.montantTotal).put("devise", "TND")
                .put("expireAt", r.expirationPaiementAt.toInstant(ZoneOffset.UTC).toString());
        db.update("INSERT INTO booking_outbox(event_id,routing_key,payload) VALUES (?,?,?)",event,key,json.toString());
    }

    private void change(Reservation r, State target, String reason) {
        if (r.statut == State.EXPIREE || r.statut == State.ANNULEE || r.statut == target) return;
        if (r.statut == State.CONFIRMEE && target != State.ANNULEE) return;
        db.update("UPDATE reservation SET statut=? WHERE id=?",target.name(),r.id);
        boolean confirmed = target == State.CONFIRMEE;
        recordChange(r,r.statut,target,reason,confirmed ? "reservation.confirmed" : "reservation.cancelled",
                confirmed ? "ReservationConfirmed" : "ReservationCancelled");
    }

    void cancel(String id, String user) {
        tx.executeWithoutResult(s -> change(find(id,true).filter(r -> r.utilisateurId.equals(user))
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND)), State.ANNULEE,"MEMBRE"));
    }

    void expire() {
        for (String id : db.queryForList("""
            SELECT id FROM reservation WHERE statut='EN_ATTENTE_PAIEMENT'
            AND expiration_paiement_at<=? LIMIT 100
            """, String.class, now())) {
            tx.executeWithoutResult(s -> find(id,true).ifPresent(r -> change(r,State.EXPIREE,"EXPIRATION")));
        }
    }

    private String uuid(JsonNode e, String name) { return UUID.fromString(e.path(name).asText()).toString(); }

    void receive(String key, JsonNode e) {
        String event = uuid(e,"eventId"), trip = uuid(e,"tripId");
        tx.executeWithoutResult(s -> {
            try {
                db.update("INSERT INTO booking_event VALUES (?)",event);
            } catch (DuplicateKeyException duplicate) { return; }
            if (key.equals("ride.cancelled")) {
                lockTrip(trip);
                db.update("UPDATE booking_trip_state SET cancelled=true WHERE trip_id=?", trip);
                db.query("SELECT * FROM reservation WHERE trajet_id=? FOR UPDATE", ROW,trip)
                        .forEach(r -> change(r,State.ANNULEE,"TRAJET_ANNULE"));
                return;
            }
            var r = find(uuid(e,"reservationId"),true).orElseThrow();
            if (key.equals("seat.rejected")) {
                // Paid in time, but the seat hold ended before Carpooling saw the confirmation: cancelling refunds.
                if (!r.trajetId.equals(trip)) throw new IllegalArgumentException("Trip mismatch");
                change(r,State.ANNULEE,"PLACE_NON_CONFIRMEE");
                return;
            }
            if (!r.trajetId.equals(trip) || !r.utilisateurId.equals(uuid(e,"userId")))
                throw new IllegalArgumentException("Payment identity mismatch");
            if (r.statut != State.EN_ATTENTE_PAIEMENT) return;
            if (!r.expirationPaiementAt.isAfter(now())) change(r, State.EXPIREE,"EXPIRATION");
            else if (key.equals("payment.failed")) change(r,State.ANNULEE,"PAIEMENT_REFUSE");
            else if (key.equals("payment.succeeded") && e.path("data").path("montant").isNumber()
                    && r.montantTotal.compareTo(e.path("data").path("montant").decimalValue()) == 0
                    && "TND".equals(e.path("data").path("devise").asText()))
                change(r,State.CONFIRMEE,"PAIEMENT_REUSSI");
            else throw new IllegalArgumentException("Unexpected payment result");
        });
    }
}
