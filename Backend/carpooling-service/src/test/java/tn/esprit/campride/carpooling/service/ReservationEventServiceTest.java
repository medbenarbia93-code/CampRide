package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.entity.Vehicule;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.EvenementReservationRejeteException;
import tn.esprit.campride.carpooling.messaging.ReservationCancelledEvent;
import tn.esprit.campride.carpooling.messaging.ReservationConfirmedEvent;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.EvenementTraiteRepository;
import tn.esprit.campride.carpooling.repository.OutboxEventRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import tn.esprit.campride.carpooling.repository.VehiculeRepository;
import tn.esprit.campride.carpooling.service.ReservationEventService.Resultat;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@DataJpaTest
@Import({ReservationEventService.class, BlocageExpirationService.class, OutboxService.class, JacksonAutoConfiguration.class})
class ReservationEventServiceTest {

    static final LocalDateTime NOW = LocalDateTime.of(2030, 1, 1, 10, 0);

    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        }
    }

    @Autowired ReservationEventService service;
    @Autowired TrajetRepository trajetRepository;
    @Autowired BlocagePlacesRepository blocageRepository;
    @Autowired VehiculeRepository vehiculeRepository;
    @Autowired EvenementTraiteRepository evenementRepository;
    @Autowired OutboxEventRepository outboxRepository;

    private Vehicule vehicule;

    @BeforeEach
    void setUp() {
        vehicule = new Vehicule();
        vehicule.setProprietaireId(UUID.randomUUID());
        vehicule.setMarque("Renault");
        vehicule.setModele("Clio");
        vehicule.setPlaque("123 TUN 4567");
        vehicule.setPlaces(4);
        vehicule = vehiculeRepository.save(vehicule);
    }

    private Trajet trajet(int dispo, StatutTrajet statut) {
        Trajet t = new Trajet();
        t.setConducteurId(vehicule.getProprietaireId());
        t.setVehicule(vehicule);
        t.setDepart("Tunis");
        t.setDestination("Tabarka");
        t.setDateDepart(NOW.plusDays(1));
        t.setPrixParPlace(new BigDecimal("10.00"));
        t.setPlacesTotales(4);
        t.setPlacesDisponibles(dispo);
        t.setStatut(statut);
        return trajetRepository.saveAndFlush(t);
    }

    private BlocagePlaces hold(Trajet t, int places, StatutBlocage statut, LocalDateTime expireAt) {
        BlocagePlaces b = new BlocagePlaces();
        b.setTrajet(t);
        b.setReservationId(UUID.randomUUID());
        b.setNombrePlaces(places);
        b.setPrixTotal(new BigDecimal("10.00").multiply(BigDecimal.valueOf(places)));
        b.setExpireAt(expireAt);
        b.setStatut(statut);
        return blocageRepository.saveAndFlush(b);
    }

    private ReservationConfirmedEvent confirmed(BlocagePlaces b) {
        return new ReservationConfirmedEvent(UUID.randomUUID(), Instant.now(), b.getReservationId(),
                b.getTrajet().getId());
    }

    private ReservationCancelledEvent cancelled(BlocagePlaces b) {
        return new ReservationCancelledEvent(UUID.randomUUID(), Instant.now(), b.getReservationId(),
                b.getTrajet().getId(), b.getNombrePlaces(), "annulation");
    }

    private Trajet reload(Trajet t) {
        trajetRepository.flush();
        return trajetRepository.findById(t.getId()).orElseThrow();
    }

    @Test
    void confirmation_marksActiveHoldConfirmedWithoutTouchingSeats() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        ReservationConfirmedEvent e = confirmed(b);

        assertThat(service.confirmer(e)).isEqualTo(Resultat.CONFIRME);

        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.CONFIRME);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(2);
        assertThat(service.dejaTraite(e.eventId())).isTrue();
    }

    @Test
    void repeatedConfirmation_sameEventAndDifferentEvent_hasNoEffect() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        ReservationConfirmedEvent e = confirmed(b);
        service.confirmer(e);

        assertThat(service.confirmer(e)).isEqualTo(Resultat.DOUBLON);
        assertThat(service.confirmer(confirmed(b))).isEqualTo(Resultat.DEJA_CONFIRME);

        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(2);
        assertThat(evenementRepository.count()).isEqualTo(2);
    }

    @Test
    void cancellation_releasesHoldAndRestoresPersistedSeatsOnce() {
        Trajet t = trajet(0, StatutTrajet.COMPLET);
        BlocagePlaces b = hold(t, 3, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        t.setPlacesDisponibles(1);
        trajetRepository.saveAndFlush(t);
        ReservationCancelledEvent e = cancelled(b);

        assertThat(service.annuler(e)).isEqualTo(Resultat.LIBERE);
        assertThat(service.annuler(e)).isEqualTo(Resultat.DOUBLON);
        assertThat(service.annuler(cancelled(b))).isEqualTo(Resultat.IGNORE);

        Trajet r = reload(t);
        assertThat(r.getPlacesDisponibles()).isEqualTo(4);
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.PUBLIE);
        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.LIBERE);
    }

    @Test
    void cancellationAfterConfirmation_releasesConfirmedHold() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        service.confirmer(confirmed(b));

        assertThat(service.annuler(cancelled(b))).isEqualTo(Resultat.LIBERE);

        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(4);
    }

    @Test
    void cancellation_neverExceedsCapacity() {
        Trajet t = trajet(4, StatutTrajet.PUBLIE); // inconsistent data: seats already full
        BlocagePlaces b = hold(t, 2, StatutBlocage.CONFIRME, NOW.plusMinutes(5));

        service.annuler(cancelled(b));

        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(4);
    }

    @Test
    void cancellation_ofExpiredOrReleasedHold_isIgnoredWithoutRestoringSeats() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces expired = hold(t, 2, StatutBlocage.EXPIRE, NOW.minusMinutes(1));
        BlocagePlaces released = hold(t, 2, StatutBlocage.LIBERE, NOW.minusMinutes(1));

        assertThat(service.annuler(cancelled(expired))).isEqualTo(Resultat.IGNORE);
        assertThat(service.annuler(cancelled(released))).isEqualTo(Resultat.IGNORE);

        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(2);
    }

    @Test
    void cancellation_onDepartedTrip_doesNotReopenIt() {
        Trajet t = trajet(0, StatutTrajet.COMPLET);
        t.setDateDepart(NOW.minusHours(1));
        trajetRepository.saveAndFlush(t);
        BlocagePlaces b = hold(t, 2, StatutBlocage.CONFIRME, NOW.plusMinutes(5));

        service.annuler(cancelled(b));

        Trajet r = reload(t);
        assertThat(r.getPlacesDisponibles()).isEqualTo(2);
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.COMPLET);
    }

    @Test
    void lateConfirmation_ofExpiredStatusHold_isRefusedAndBookingIsToldOnce() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.EXPIRE, NOW.minusMinutes(1));
        ReservationConfirmedEvent e = confirmed(b);

        assertThat(service.confirmer(e)).isEqualTo(Resultat.REJETE_TARDIF);
        assertThat(service.confirmer(e)).isEqualTo(Resultat.DOUBLON); // a redelivery announces nothing twice

        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.EXPIRE);
        assertThat(service.dejaTraite(e.eventId())).isTrue();
        assertThat(outboxRepository.findAll()).singleElement().satisfies(o -> {
            assertThat(o.getRoutingKey()).isEqualTo("seat.rejected");
            assertThat(o.getAggregateId()).isEqualTo(b.getReservationId()); // never blocks the events of the trip
            assertThat(o.getPayload()).contains("\"eventType\":\"SeatRejected\"",
                    "\"reservationId\":\"" + b.getReservationId(), "\"tripId\":\"" + t.getId());
        });
    }

    @Test
    void lateConfirmation_ofDueButUnreapedHold_expiresItOnceAndIsRejected() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.minusSeconds(1));

        assertThat(service.confirmer(confirmed(b))).isEqualTo(Resultat.REJETE_TARDIF);
        assertThat(service.confirmer(confirmed(b))).isEqualTo(Resultat.REJETE_TARDIF);

        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.EXPIRE);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(4); // restored exactly once
    }

    @Test
    void lateConfirmation_ofReleasedHold_isRejected() {
        Trajet t = trajet(4, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.LIBERE, NOW.plusMinutes(5));

        assertThat(service.confirmer(confirmed(b))).isEqualTo(Resultat.REJETE_TARDIF);
    }

    @Test
    void unknownReservationOrTrip_isRejectedForReconciliation() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));

        assertThatThrownBy(() -> service.confirmer(new ReservationConfirmedEvent(
                UUID.randomUUID(), Instant.now(), UUID.randomUUID(), t.getId())))
                .isInstanceOf(EvenementReservationRejeteException.class).hasMessageContaining("Reservation inconnue");
        assertThatThrownBy(() -> service.annuler(new ReservationCancelledEvent(
                UUID.randomUUID(), Instant.now(), b.getReservationId(), UUID.randomUUID(), 2, null)))
                .isInstanceOf(EvenementReservationRejeteException.class).hasMessageContaining("Trajet inconnu");
    }

    @Test
    void mismatchedTripOrQuantity_isRejectedAndChangesNothing() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        Trajet other = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));

        assertThatThrownBy(() -> service.confirmer(new ReservationConfirmedEvent(
                UUID.randomUUID(), Instant.now(), b.getReservationId(), other.getId())))
                .isInstanceOf(EvenementReservationRejeteException.class).hasMessageContaining("n'appartient pas");
        assertThatThrownBy(() -> service.annuler(new ReservationCancelledEvent(
                UUID.randomUUID(), Instant.now(), b.getReservationId(), t.getId(), 3, null)))
                .isInstanceOf(EvenementReservationRejeteException.class).hasMessageContaining("nombrePlaces");

        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.ACTIF);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(2);
    }

    @Test
    void confirmation_afterTripCancellation_isRejectedAndChangesNothing() {
        Trajet t = trajet(2, StatutTrajet.ANNULE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        ReservationConfirmedEvent e = confirmed(b);

        assertThatThrownBy(() -> service.confirmer(e))
                .isInstanceOf(EvenementReservationRejeteException.class).hasMessageContaining("ANNULE");

        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.ACTIF);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(2);
        assertThat(reload(t).getStatut()).isEqualTo(StatutTrajet.ANNULE);
        assertThat(service.dejaTraite(e.eventId())).isFalse(); // stays reconcilable on redelivery
    }

    @Test
    void confirmation_onCompletedTrip_isRejectedAndChangesNothing() {
        Trajet t = trajet(2, StatutTrajet.TERMINE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        ReservationConfirmedEvent e = confirmed(b);

        assertThatThrownBy(() -> service.confirmer(e))
                .isInstanceOf(EvenementReservationRejeteException.class).hasMessageContaining("TERMINE");

        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.ACTIF);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(2);
        assertThat(service.dejaTraite(e.eventId())).isFalse();
    }

    @Test
    void confirmation_ofTheLastReservedSeat_onFullTrip_isAccepted() {
        Trajet t = trajet(0, StatutTrajet.COMPLET); // this hold took the last seats
        BlocagePlaces b = hold(t, 4, StatutBlocage.ACTIF, NOW.plusMinutes(5));

        assertThat(service.confirmer(confirmed(b))).isEqualTo(Resultat.CONFIRME);

        Trajet r = reload(t);
        assertThat(blocageRepository.findById(b.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.CONFIRME);
        assertThat(r.getPlacesDisponibles()).isZero();
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.COMPLET);
    }

    @Test
    void duplicateConfirmation_onFullTrip_neverChangesSeatsOrStatus() {
        Trajet t = trajet(0, StatutTrajet.COMPLET);
        BlocagePlaces b = hold(t, 4, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        ReservationConfirmedEvent e = confirmed(b);

        assertThat(service.confirmer(e)).isEqualTo(Resultat.CONFIRME);
        assertThat(service.confirmer(e)).isEqualTo(Resultat.DOUBLON);
        assertThat(service.confirmer(confirmed(b))).isEqualTo(Resultat.DEJA_CONFIRME);

        Trajet r = reload(t);
        assertThat(r.getPlacesDisponibles()).isZero();
        assertThat(r.getStatut()).isEqualTo(StatutTrajet.COMPLET);
        assertThat(evenementRepository.count()).isEqualTo(2);
    }

    @Test
    void duplicateConfirmation_afterTripCancellation_staysIdempotent() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces b = hold(t, 2, StatutBlocage.ACTIF, NOW.plusMinutes(5));
        ReservationConfirmedEvent e = confirmed(b);
        service.confirmer(e);
        t.setStatut(StatutTrajet.ANNULE);
        trajetRepository.saveAndFlush(t);

        assertThat(service.confirmer(e)).isEqualTo(Resultat.DOUBLON);
        assertThat(service.confirmer(confirmed(b))).isEqualTo(Resultat.DEJA_CONFIRME);
        assertThat(reload(t).getPlacesDisponibles()).isEqualTo(2);
    }

    @Test
    void confirmation_atTheExactExpirationInstant_isLate_oneNanoBeforeIsAccepted() {
        Trajet t = trajet(2, StatutTrajet.PUBLIE);
        BlocagePlaces due = hold(t, 1, StatutBlocage.ACTIF, NOW);
        BlocagePlaces live = hold(t, 1, StatutBlocage.ACTIF, NOW.plusNanos(1));

        assertThat(service.confirmer(confirmed(due))).isEqualTo(Resultat.REJETE_TARDIF);
        assertThat(blocageRepository.findById(due.getId()).orElseThrow().getStatut()).isEqualTo(StatutBlocage.EXPIRE);
        assertThat(service.confirmer(confirmed(live))).isEqualTo(Resultat.CONFIRME);
    }

    @Test
    void invalidPayloads_areRejectedBeforeAnyDatabaseWork() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> service.confirmer(new ReservationConfirmedEvent(null, Instant.now(), id, id)))
                .isInstanceOf(EvenementReservationRejeteException.class);
        assertThatThrownBy(() -> service.confirmer(new ReservationConfirmedEvent(id, Instant.now(), null, id)))
                .isInstanceOf(EvenementReservationRejeteException.class);
        assertThatThrownBy(() -> service.annuler(new ReservationCancelledEvent(id, Instant.now(), id, id, 0, null)))
                .isInstanceOf(EvenementReservationRejeteException.class);
        assertThatThrownBy(() -> service.annuler(new ReservationCancelledEvent(id, Instant.now(), id, null, 1, null)))
                .isInstanceOf(EvenementReservationRejeteException.class);
        assertThat(evenementRepository.count()).isZero();
    }
}
