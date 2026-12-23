package tn.esprit.campride.carpooling.service;

import tn.esprit.campride.carpooling.dto.BlocageRequestDTO;
import tn.esprit.campride.carpooling.dto.BlocageResponseDTO;
import tn.esprit.campride.carpooling.entity.BlocagePlaces;
import tn.esprit.campride.carpooling.entity.Trajet;
import tn.esprit.campride.carpooling.enums.StatutBlocage;
import tn.esprit.campride.carpooling.enums.StatutTrajet;
import tn.esprit.campride.carpooling.exception.BlocageConflitException;
import tn.esprit.campride.carpooling.exception.PlacesInsuffisantesException;
import tn.esprit.campride.carpooling.exception.TrajetInvalideException;
import tn.esprit.campride.carpooling.exception.TrajetNotFoundException;
import tn.esprit.campride.carpooling.exception.TrajetStatutInvalideException;
import tn.esprit.campride.carpooling.repository.BlocagePlacesRepository;
import tn.esprit.campride.carpooling.repository.TrajetRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

@Service
@Validated
@Transactional(readOnly = true)
public class BlocagePlacesServiceImpl implements IBlocagePlacesService {

    static final long DUREE_BLOCAGE_MINUTES = 15;
    /** Largest value of blocage_places.prix_total, DECIMAL(12,2). */
    static final BigDecimal PRIX_TOTAL_MAX = new BigDecimal("9999999999.99");

    private final TrajetRepository trajetRepository;
    private final BlocagePlacesRepository blocageRepository;
    private final Clock clock;
    private final BlocageExpirationService expirationService;

    public BlocagePlacesServiceImpl(TrajetRepository trajetRepository, BlocagePlacesRepository blocageRepository,
                                    Clock clock, BlocageExpirationService expirationService) {
        this.expirationService = expirationService;
        this.trajetRepository = trajetRepository;
        this.blocageRepository = blocageRepository;
        this.clock = clock;
    }

    /**
     * The trip row is locked (PESSIMISTIC_WRITE) first, so concurrent holds, modifications and
     * cancellations of one trip are serialized, including duplicate requests for the same reservation.
     */
    @Override
    @Transactional
    public Resultat bloquerPlaces(UUID trajetId, BlocageRequestDTO dto) {
        LocalDateTime now = LocalDateTime.now(clock);
        int demandees = dto.getNombrePlaces();
        Trajet trajet = trajetRepository.findByIdForUpdate(trajetId)
                .orElseThrow(() -> new TrajetNotFoundException(trajetId));

        BlocagePlaces existant = blocageRepository.findByReservationId(dto.getReservationId()).orElse(null);
        if (existant != null) {
            boolean identiqueActif = existant.getTrajet().getId().equals(trajetId)
                    && existant.getNombrePlaces() == demandees
                    && existant.getStatut() == StatutBlocage.ACTIF
                    && existant.getExpireAt().isAfter(now);
            if (!identiqueActif) {
                throw new BlocageConflitException(
                        "reservationId deja utilise par un blocage different, expire ou inactif");
            }
            requireOuvert(trajet, now);
            return new Resultat(toDto(existant), false);
        }

        requireOuvert(trajet, now);
        if (!placesSuffisantes(trajet, demandees)) {
            // reconcile expired holds before rejecting (same transaction, trip already locked)
            expirationService.expirerPourTrajet(trajetId);
        }
        if (!placesSuffisantes(trajet, demandees)) {
            throw new PlacesInsuffisantesException("Places disponibles insuffisantes : "
                    + trajet.getPlacesDisponibles() + " restantes, " + demandees + " demandees");
        }

        // exact total from the locked trip's price; checked before any seat or hold is touched
        BigDecimal prixTotal = trajet.getPrixParPlace().multiply(BigDecimal.valueOf(demandees))
                .setScale(2, RoundingMode.HALF_UP);
        if (prixTotal.compareTo(PRIX_TOTAL_MAX) > 0) {
            throw new TrajetInvalideException("Prix total du blocage (" + prixTotal.toPlainString()
                    + ") superieur au maximum autorise (" + PRIX_TOTAL_MAX.toPlainString() + ")");
        }

        int restantes = trajet.getPlacesDisponibles() - demandees;
        trajet.setPlacesDisponibles(restantes);
        if (restantes == 0) {
            trajet.setStatut(StatutTrajet.COMPLET);
        }
        trajetRepository.saveAndFlush(trajet);

        BlocagePlaces blocage = new BlocagePlaces();
        blocage.setTrajet(trajet);
        blocage.setReservationId(dto.getReservationId());
        blocage.setNombrePlaces(demandees);
        blocage.setPrixTotal(prixTotal);
        blocage.setExpireAt(now.plusMinutes(DUREE_BLOCAGE_MINUTES));
        blocage.setStatut(StatutBlocage.ACTIF);
        // flush now so a unique-constraint race on reservationId fails inside this transaction
        return new Resultat(toDto(blocageRepository.saveAndFlush(blocage)), true);
    }

    private static boolean placesSuffisantes(Trajet t, int demandees) {
        return t.getStatut() != StatutTrajet.COMPLET && t.getPlacesDisponibles() >= demandees;
    }

    private static void requireOuvert(Trajet t, LocalDateTime now) {
        if (t.getStatut() == StatutTrajet.ANNULE || t.getStatut() == StatutTrajet.TERMINE) {
            throw new TrajetStatutInvalideException("Trajet " + t.getStatut() + " : blocage impossible");
        }
        if (!t.getDateDepart().isAfter(now)) {
            throw new TrajetStatutInvalideException("Trajet deja parti : blocage impossible");
        }
    }

    /** The column is in this machine's zone, the answer in UTC: Booking may run in another zone. */
    private BlocageResponseDTO toDto(BlocagePlaces b) {
        LocalDateTime expireAt = b.getExpireAt().atZone(clock.getZone())
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        return new BlocageResponseDTO(b.getId(), expireAt, b.getPrixTotal());
    }
}
