package tn.esprit.campride.payment;

import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.payment.dto.*;
import tn.esprit.campride.payment.entity.*;
import tn.esprit.campride.payment.repository.PaiementRepository;
import tn.esprit.campride.payment.service.PaiementService;

@Service
class PaymentFlow {
    private final JdbcTemplate db;
    private final PaiementService payments;
    private final PaiementRepository repository;
    private final ObjectMapper mapper;
    private final boolean simulateFailure;

    PaymentFlow(JdbcTemplate db, PaiementService payments, PaiementRepository repository,
                ObjectMapper mapper, @Value("${payment.simulate-failure:false}") boolean simulateFailure) {
        this.db = db;
        this.payments = payments;
        this.repository = repository;
        this.mapper = mapper;
        this.simulateFailure = simulateFailure;
    }

    record Flow(String reservation, String user, String trip, boolean cancelled, String payment) {}

    private String id(JsonNode e,String name) { return UUID.fromString(e.path(name).asText()).toString(); }

    @Transactional
    public void receive(String key, JsonNode e) {
        String reservation=id(e,"reservationId"), user=id(e,"userId"), trip=id(e,"tripId");
        try {
            db.update("INSERT INTO payment_event VALUES (?)",id(e,"eventId"));
        } catch (DuplicateKeyException replay) { return; }
        // Serialize both event types, including a cancellation delivered before the payment request.
        db.update("""
            INSERT INTO payment_flow(reservation_id,user_id,trip_id,cancelled) VALUES (?,?,?,false)
            ON DUPLICATE KEY UPDATE reservation_id=?
            """, reservation,user,trip,reservation);
        Flow flow=db.queryForObject("SELECT * FROM payment_flow WHERE reservation_id=? FOR UPDATE",
                (rs,n)->new Flow(rs.getString(1),rs.getString(2),rs.getString(3),rs.getBoolean(4),rs.getString(5)),reservation);
        if (!user.equals(flow.user) || !trip.equals(flow.trip)) throw new IllegalArgumentException("Conflicting identity");
        if (flow.cancelled) return;
        if ("reservation.cancelled".equals(key)) {
            db.update("UPDATE payment_flow SET cancelled=true WHERE reservation_id=?",reservation);
            if (flow.payment != null) refund(flow);
            return;
        }
        if (!"payment.requested".equals(key)) throw new IllegalArgumentException("Unsupported event");
        if (flow.payment != null) return;
        var data=e.path("data");
        if (!data.path("montant").isNumber() || !"TND".equals(data.path("devise").asText()))
            throw new IllegalArgumentException("Invalid payment");
        var amount=data.path("montant").decimalValue().setScale(2);
        if (amount.signum()<0 || amount.precision()>10) throw new IllegalArgumentException("Invalid amount");
        boolean failed=simulateFailure || !Instant.parse(data.path("expireAt").asText()).isAfter(Instant.now());
        var result=payments.traiterPaiement(new PaiementRequest(reservation,user,amount,"TND",
                MethodePaiement.CARTE_SIMULEE,"booking/"+reservation));
        if (!user.equals(result.getUtilisateurId()) || !reservation.equals(result.getReservationId())
                || amount.compareTo(result.getMontant())!=0) throw new IllegalStateException("Payment key conflict");
        if (failed) payments.updateStatut(result.getId(),StatutPaiement.ECHOUE);
        db.update("UPDATE payment_flow SET payment_id=? WHERE reservation_id=?",result.getId(),reservation);
        publish(flow,result.getId(),amount,failed?"payment.failed":"payment.succeeded",failed?"PaymentFailed":"PaymentSucceeded");
    }

    private void refund(Flow flow) {
        var payment=repository.lockById(flow.payment).orElseThrow();
        if (payment.getStatut()==StatutPaiement.ECHOUE || payment.getStatut()==StatutPaiement.REMBOURSE) return;
        BigDecimal paidBack=payment.getRemboursements().stream()
                .filter(r -> r.getStatut()!=StatutRemboursement.REFUSE)
                .map(Remboursement::getMontant).reduce(BigDecimal.ZERO,BigDecimal::add);
        BigDecimal balance=payment.getMontant().subtract(paidBack);
        if (balance.signum()<=0) return;
        payments.creerRemboursement(flow.payment,new RemboursementRequest(balance,"Reservation annulee"));
        publish(flow,flow.payment,balance,"refund.completed","RefundCompleted");
    }

    private void publish(Flow f,String payment,BigDecimal amount,String key,String type) {
        String event=UUID.randomUUID().toString();
        var json=mapper.createObjectNode().put("eventId",event).put("eventType",type)
                .put("occurredAt",Instant.now().toString()).put("reservationId",f.reservation)
                .put("paymentId",payment).put("tripId",f.trip).put("userId",f.user);
        json.putArray("recipients").add(f.user);
        json.putObject("data").put("montant",amount).put("devise","TND");
        db.update("INSERT INTO payment_outbox(event_id,routing_key,payload) VALUES (?,?,?)",event,key,json.toString());
    }
}
