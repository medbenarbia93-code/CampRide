package tn.esprit.campride.camping.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tn.esprit.campride.camping.dto.Dtos.MembreInterne;
import tn.esprit.campride.camping.dto.Dtos.OrganisateurInterne;
import tn.esprit.campride.camping.dto.Dtos.SortieModification;
import tn.esprit.campride.camping.dto.Dtos.SortieRequest;
import tn.esprit.campride.camping.dto.Dtos.SortieResponse;
import tn.esprit.campride.camping.entity.LieuCamping;
import tn.esprit.campride.camping.entity.Participation;
import tn.esprit.campride.camping.entity.SortieCamping;
import tn.esprit.campride.camping.enums.StatutParticipation;
import tn.esprit.campride.camping.enums.StatutSortie;
import tn.esprit.campride.camping.exception.ErreurMetier;
import tn.esprit.campride.camping.messaging.JournalEvenements;
import tn.esprit.campride.camping.repository.LieuRepository;
import tn.esprit.campride.camping.repository.ParticipationRepository;
import tn.esprit.campride.camping.repository.SortieRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class SortieService {

    /** Lower bound of the search when no date is given (a null parameter would be untyped in the query). */
    private static final LocalDate SANS_DATE_MIN = LocalDate.of(1970, 1, 1);

    private final SortieRepository sorties;
    private final LieuRepository lieux;
    private final ParticipationRepository participations;
    private final VerificationOrganisateur verification;
    private final JournalEvenements evenements;
    private final TransactionTemplate transaction;
    private final Clock horloge;

    public SortieService(SortieRepository sorties, LieuRepository lieux, ParticipationRepository participations,
                         VerificationOrganisateur verification, JournalEvenements evenements,
                         TransactionTemplate transaction, Clock horloge) {
        this.sorties = sorties;
        this.lieux = lieux;
        this.participations = participations;
        this.verification = verification;
        this.evenements = evenements;
        this.transaction = transaction;
        this.horloge = horloge;
    }

    /** The organiser is enrolled with the outing and takes one of its places. */
    public SortieResponse creer(UUID organisateurId, SortieRequest r) {
        verifierPeriode(r.dateDebut(), r.dateFin());
        verifierDebutNonPasse(r.dateDebut());
        verification.verifier(organisateurId); // outside the transaction: it may call another service
        return transaction.execute(etat -> {
            SortieCamping sortie = sorties.save(new SortieCamping(organisateurId, lieu(r.lieuId()),
                    r.titre().strip(), r.description(), r.dateDebut(), r.dateFin(), r.capaciteMax()));
            Participation organisateur = new Participation(sortie, organisateurId);
            organisateur.confirmer(LocalDateTime.now(horloge));
            participations.save(organisateur);
            evenements.sortieCreee(sortie);
            return SortieResponse.de(sortie, 1, aujourdhui());
        });
    }

    @Transactional(readOnly = true)
    public List<SortieResponse> rechercher(String lieu, LocalDate dateDebut) {
        List<SortieCamping> trouvees = sorties.rechercher(motif(lieu),
                dateDebut == null ? SANS_DATE_MIN : dateDebut, aujourdhui(), StatutSortie.ANNULEE);
        Map<UUID, Long> effectifs = trouvees.isEmpty() ? Map.of() : participations
                .effectifs(trouvees.stream().map(SortieCamping::getId).toList(), StatutParticipation.CONFIRMEE)
                .stream().collect(Collectors.toMap(ParticipationRepository.Effectif::getSortieId,
                        ParticipationRepository.Effectif::getNombre));
        return trouvees.stream()
                .map(s -> SortieResponse.de(s, effectifs.getOrDefault(s.getId(), 0L), aujourdhui())).toList();
    }

    @Transactional(readOnly = true)
    public SortieResponse consulter(UUID id) {
        return reponse(sorties.findById(id).orElseThrow(SortieService::inconnue));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SortieResponse modifier(UUID id, UUID appelant, SortieModification m) {
        SortieCamping sortie = sortieModifiable(id, appelant);
        if (sortie.statutAu(aujourdhui()) != StatutSortie.PLANIFIEE) {
            throw ErreurMetier.conflit("Seule une sortie planifiée peut être modifiée");
        }
        LocalDate debut = m.dateDebut() != null ? m.dateDebut() : sortie.getDateDebut();
        LocalDate fin = m.dateFin() != null ? m.dateFin() : sortie.getDateFin();
        verifierPeriode(debut, fin);
        if (m.dateDebut() != null) {
            verifierDebutNonPasse(debut);
        }
        if (m.capaciteMax() != null) {
            if (m.capaciteMax() < participations.countBySortieIdAndStatut(id, StatutParticipation.CONFIRMEE)) {
                throw ErreurMetier.conflit("La capacité ne peut pas être inférieure au nombre de participants");
            }
            sortie.setCapaciteMax(m.capaciteMax());
        }
        if (m.lieuId() != null) {
            sortie.setLieu(lieu(m.lieuId()));
        }
        if (m.titre() != null) {
            sortie.setTitre(m.titre().strip());
        }
        if (m.description() != null) {
            sortie.setDescription(m.description());
        }
        sortie.setDateDebut(debut);
        sortie.setDateFin(fin);
        evenements.sortieModifiee(sortie, participants(id));
        return reponse(sortie);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void annuler(UUID id, UUID appelant) {
        SortieCamping sortie = sortieModifiable(id, appelant);
        StatutSortie statut = sortie.statutAu(aujourdhui());
        if (statut == StatutSortie.ANNULEE || statut == StatutSortie.TERMINEE) {
            throw ErreurMetier.conflit("Cette sortie est déjà annulée ou terminée");
        }
        sortie.annuler();
        evenements.sortieModifiee(sortie, participants(id));
    }

    /** "active": neither cancelled nor over. */
    @Transactional(readOnly = true)
    public MembreInterne membre(UUID outingId, UUID userId) {
        SortieCamping sortie = sorties.findById(outingId).orElseThrow(SortieService::inconnue);
        return new MembreInterne(outingId, userId, sortie.getOrganisateurId(), participations
                .existsBySortieIdAndUtilisateurIdAndStatut(outingId, userId, StatutParticipation.CONFIRMEE),
                active(sortie));
    }

    @Transactional(readOnly = true)
    public OrganisateurInterne organisateur(UUID outingId) {
        SortieCamping sortie = sorties.findById(outingId).orElseThrow(SortieService::inconnue);
        return new OrganisateurInterne(outingId, sortie.getOrganisateurId(), active(sortie));
    }

    private boolean active(SortieCamping sortie) {
        StatutSortie statut = sortie.statutAu(aujourdhui());
        return statut == StatutSortie.PLANIFIEE || statut == StatutSortie.EN_COURS;
    }

    private List<UUID> participants(UUID sortieId) {
        return participations.findBySortieIdAndStatutOrderByDateInscription(sortieId, StatutParticipation.CONFIRMEE)
                .stream().map(Participation::getUtilisateurId).toList();
    }

    private SortieCamping sortieModifiable(UUID id, UUID appelant) {
        SortieCamping sortie = sorties.verrouiller(id).orElseThrow(SortieService::inconnue);
        if (!sortie.getOrganisateurId().equals(appelant)) {
            throw ErreurMetier.interdit("Seul l'organisateur peut gérer cette sortie");
        }
        return sortie;
    }

    private SortieResponse reponse(SortieCamping s) {
        return SortieResponse.de(s,
                participations.countBySortieIdAndStatut(s.getId(), StatutParticipation.CONFIRMEE), aujourdhui());
    }

    private LieuCamping lieu(UUID id) {
        return lieux.findById(id).orElseThrow(() -> ErreurMetier.requeteInvalide("Lieu de camping inconnu"));
    }

    private LocalDate aujourdhui() {
        return LocalDate.now(horloge);
    }

    private void verifierDebutNonPasse(LocalDate debut) {
        if (debut.isBefore(aujourdhui())) {
            throw ErreurMetier.requeteInvalide("La date de début est passée");
        }
    }

    private static void verifierPeriode(LocalDate debut, LocalDate fin) {
        if (fin.isBefore(debut)) {
            throw ErreurMetier.requeteInvalide("La date de fin précède la date de début");
        }
    }

    /** Lower-cased and with the LIKE wildcards of the user's text neutralised. */
    private static String motif(String lieu) {
        return lieu == null ? "" : lieu.strip().toLowerCase(Locale.ROOT)
                .replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    static ErreurMetier inconnue() {
        return ErreurMetier.introuvable("Sortie introuvable");
    }
}
