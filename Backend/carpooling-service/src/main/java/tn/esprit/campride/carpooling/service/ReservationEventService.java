package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.EvenementTraite;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.EvenementReservationRejeteException;
import tn.esprit.campride.carpooling.messaging.ReservationCancelledEvent;
import tn.esprit.campride.carpooling.messaging.ReservationConfirmedEvent;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.EvenementTraiteRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies reservation events in one transaction: lock the trip, then the hold (same order as seat
 * blocking and expiration), apply the state change, and record the event id last. A failure anywhere rolls
 * back both the business change and the ledger row, so redelivery is always safe. Idempotency across
 * different event ids comes from the hold state machine itself.
 */
@Service
@Transactional(readOnly = true)
public class ReservationEventService {

    public enum Resultat {
        CONFIRME, DEJA_CONFIRME, LIBERE, IGNORE, DOUBLON,
        /** Confirmation of a hold that is expired or released: must be reconciled, never applied. */
        REJETE_TARDIF
    }

    private final TrajetRepository trajetRepository;
    private final BlocagePlacesRepository blocageRepository;
    private final EvenementTraiteRepository evenementRepository;
    private final BlocageExpirationService expirationService;
    private final Clock clock;

    public ReservationEventService(TrajetRepository trajetRepository, BlocagePlacesRepository blocageRepository,
                                   EvenementTraiteRepository evenementRepository,
                                   BlocageExpirationService expirationService, Clock clock) {
        this.trajetRepository = trajetRepository;
        this.blocageRepository = blocageRepository;
        this.evenementRepository = evenementRepository;
        this.expirationService = expirationService;
        this.clock = clock;
    }

    public boolean dejaTraite(UUID eventId) {
        return eventId != null && evenementRepository.existsByEventId(eventId);
    }

    @Transactional
    public Resultat confirmer(ReservationConfirmedEvent e) {
        if (e == null || e.eventId() == null || e.reservationId() == null || e.tripId() == null) {
            throw new EvenementReservationRejeteException("ReservationConfirmed invalide : identifiants requis");
        }
        if (evenementRepository.existsByEventId(e.eventId())) {
            return Resultat.DOUBLON;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Trajet trajet = verrouillerTrajet(e.tripId());
        BlocagePlaces blocage = verrouillerBlocage(e.reservationId(), trajet);

        Resultat resultat;
        if (blocage.getStatut() == StatutBlocage.CONFIRME) {
            resultat = Resultat.DEJA_CONFIRME;
        } else if (blocage.getStatut() == StatutBlocage.ACTIF && blocage.getExpireAt().isAfter(now)) {
            // a new confirmation is only valid on an open trip (PUBLIE, or COMPLET once the last seat is held)
            if (trajet.getStatut() == StatutTrajet.ANNULE || trajet.getStatut() == StatutTrajet.TERMINE) {
                throw new EvenementReservationRejeteException("ReservationConfirmed refuse : trajet "
                        + trajet.getId() + " " + trajet.getStatut() + " (reconciliation requise)");
            }
            blocage.setStatut(StatutBlocage.CONFIRME);
            blocageRepository.saveAndFlush(blocage);
            resultat = Resultat.CONFIRME;
        } else {
            if (blocage.getStatut() == StatutBlocage.ACTIF) {
                // due but not yet reaped: expire it now (restores seats once) and refuse the confirmation
                expirationService.expirerPourTrajet(trajet.getId());
            }
            return Resultat.REJETE_TARDIF; // nothing recorded: retried, then dead-lettered for reconciliation
        }
        enregistrer(e.eventId(), "ReservationConfirmed", e.reservationId(), now);
        return resultat;
    }

    @Transactional
    public Resultat annuler(ReservationCancelledEvent e) {
        if (e == null || e.eventId() == null || e.reservationId() == null || e.tripId() == null
                || e.nombrePlaces() < 1) {
            throw new EvenementReservationRejeteException(
                    "ReservationCancelled invalide : identifiants et nombrePlaces > 0 requis");
        }
        if (evenementRepository.existsByEventId(e.eventId())) {
            return Resultat.DOUBLON;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Trajet trajet = verrouillerTrajet(e.tripId());
        BlocagePlaces blocage = verrouillerBlocage(e.reservationId(), trajet);
        if (blocage.getNombrePlaces() != e.nombrePlaces()) {
            throw new EvenementReservationRejeteException(
                    "ReservationCancelled incoherent : nombrePlaces different du blocage");
        }

        Resultat resultat = Resultat.IGNORE; // already released or expired: seats were restored elsewhere
        if (blocage.getStatut() == StatutBlocage.ACTIF || blocage.getStatut() == StatutBlocage.CONFIRME) {
            blocage.setStatut(StatutBlocage.LIBERE);
            // persisted quantity, never the event's; capped at capacity; reopening rules as for expiration
            int disponibles = Math.min(trajet.getPlacesTotales(),
                    trajet.getPlacesDisponibles() + blocage.getNombrePlaces());
            trajet.setPlacesDisponibles(disponibles);
            if (trajet.getStatut() == StatutTrajet.COMPLET && disponibles > 0
                    && trajet.getDateDepart().isAfter(now)) {
                trajet.setStatut(StatutTrajet.PUBLIE);
            }
            trajetRepository.saveAndFlush(trajet);
            blocageRepository.saveAndFlush(blocage);
            resultat = Resultat.LIBERE;
        }
        enregistrer(e.eventId(), "ReservationCancelled", e.reservationId(), now);
        return resultat;
    }

    private Trajet verrouillerTrajet(UUID tripId) {
        return trajetRepository.findByIdForUpdate(tripId).orElseThrow(() ->
                new EvenementReservationRejeteException("Trajet inconnu : " + tripId));
    }

    private BlocagePlaces verrouillerBlocage(UUID reservationId, Trajet trajet) {
        BlocagePlaces blocage = blocageRepository.findByReservationIdForUpdate(reservationId).orElseThrow(() ->
                new EvenementReservationRejeteException("Reservation inconnue : " + reservationId));
        if (!blocage.getTrajet().getId().equals(trajet.getId())) {
            throw new EvenementReservationRejeteException(
                    "Reservation " + reservationId + " n'appartient pas au trajet " + trajet.getId());
        }
        return blocage;
    }

    private void enregistrer(UUID eventId, String type, UUID reservationId, LocalDateTime now) {
        EvenementTraite t = new EvenementTraite();
        t.setEventId(eventId);
        t.setType(type);
        t.setReservationId(reservationId);
        t.setTraiteAt(now);
        evenementRepository.saveAndFlush(t); // unique event_id: concurrent duplicate fails here and rolls back
    }
}
