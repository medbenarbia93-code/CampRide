package tn.esprit.campride.camping.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.camping.dto.Dtos.ParticipationResponse;
import tn.esprit.campride.camping.entity.Participation;
import tn.esprit.campride.camping.entity.SortieCamping;
import tn.esprit.campride.camping.enums.StatutParticipation;
import tn.esprit.campride.camping.enums.StatutSortie;
import tn.esprit.campride.camping.exception.ErreurMetier;
import tn.esprit.campride.camping.messaging.JournalEvenements;
import tn.esprit.campride.camping.repository.ParticipationRepository;
import tn.esprit.campride.camping.repository.SortieRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class ParticipationService {

    private final SortieRepository sorties;
    private final ParticipationRepository participations;
    private final JournalEvenements evenements;
    private final Clock horloge;

    public ParticipationService(SortieRepository sorties, ParticipationRepository participations,
                                JournalEvenements evenements, Clock horloge) {
        this.sorties = sorties;
        this.participations = participations;
        this.evenements = evenements;
        this.horloge = horloge;
    }

    /** Confirmed at once while places remain. READ_COMMITTED: the count must see what was committed before the lock. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ParticipationResponse rejoindre(UUID sortieId, UUID utilisateurId) {
        SortieCamping sortie = sorties.verrouiller(sortieId).orElseThrow(SortieService::inconnue);
        if (sortie.statutAu(LocalDate.now(horloge)) != StatutSortie.PLANIFIEE) {
            throw ErreurMetier.conflit("Les inscriptions à cette sortie sont closes");
        }
        Participation participation = participations.findBySortieIdAndUtilisateurId(sortieId, utilisateurId)
                .orElseGet(() -> new Participation(sortie, utilisateurId));
        if (participation.getStatut() == StatutParticipation.CONFIRMEE) {
            throw ErreurMetier.conflit("Vous participez déjà à cette sortie");
        }
        if (participation.getStatut() == StatutParticipation.REFUSEE) {
            throw ErreurMetier.conflit("Votre inscription à cette sortie a été refusée");
        }
        if (participations.countBySortieIdAndStatut(sortieId, StatutParticipation.CONFIRMEE)
                >= sortie.getCapaciteMax()) {
            throw ErreurMetier.conflit("La sortie est complète");
        }
        participation.confirmer(LocalDateTime.now(horloge));
        participation = participations.save(participation);
        evenements.participantInscrit(sortie, utilisateurId);
        return ParticipationResponse.de(participation);
    }

    /** By the participant themself or by the organiser. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void quitter(UUID sortieId, UUID utilisateurId, UUID appelant) {
        SortieCamping sortie = sorties.verrouiller(sortieId).orElseThrow(SortieService::inconnue);
        boolean organisateur = sortie.getOrganisateurId().equals(appelant);
        if (!organisateur && !appelant.equals(utilisateurId)) {
            throw ErreurMetier.interdit("Vous ne pouvez pas retirer ce participant");
        }
        if (sortie.getOrganisateurId().equals(utilisateurId)) {
            throw ErreurMetier.conflit("L'organisateur ne peut pas quitter sa sortie : il peut l'annuler");
        }
        StatutSortie statut = sortie.statutAu(LocalDate.now(horloge));
        if (statut == StatutSortie.TERMINEE || statut == StatutSortie.ANNULEE) {
            throw ErreurMetier.conflit("Cette sortie est annulée ou terminée");
        }
        Participation participation = participations.findBySortieIdAndUtilisateurId(sortieId, utilisateurId)
                .filter(p -> p.getStatut() == StatutParticipation.CONFIRMEE)
                .orElseThrow(() -> ErreurMetier.introuvable("Participation introuvable"));
        participation.annuler();
        evenements.participantParti(sortie, utilisateurId);
    }

    /** Visible to the organiser and to confirmed participants. */
    @Transactional(readOnly = true)
    public List<ParticipationResponse> lister(UUID sortieId, UUID appelant) {
        SortieCamping sortie = sorties.findById(sortieId).orElseThrow(SortieService::inconnue);
        if (!sortie.getOrganisateurId().equals(appelant) && !participations
                .existsBySortieIdAndUtilisateurIdAndStatut(sortieId, appelant, StatutParticipation.CONFIRMEE)) {
            throw ErreurMetier.interdit("Réservé aux participants de la sortie");
        }
        return participations.findBySortieIdAndStatutOrderByDateInscription(sortieId, StatutParticipation.CONFIRMEE)
                .stream().map(ParticipationResponse::de).toList();
    }
}
