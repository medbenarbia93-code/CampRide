package tn.esprit.campride.equipment.messaging;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tn.esprit.campride.equipment.entity.BesoinMateriel;
import tn.esprit.campride.equipment.entity.ContributionMateriel;
import tn.esprit.campride.equipment.enums.StatutContribution;
import tn.esprit.campride.equipment.repository.BesoinRepository;
import tn.esprit.campride.equipment.repository.ContributionRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/** Applies a Camping event once: the deduplication marker and the effects share one transaction. */
@Service
public class TraitementEvenements {

    private record Base(String nom, int quantite, String unite) {
    }

    /** Suggested for a new outing; the organiser can delete what does not apply. */
    private static final List<Base> LISTE_DE_BASE = List.of(
            new Base("Tente", 2, "tente"), new Base("Réchaud", 1, "réchaud"),
            new Base("Trousse de secours", 1, "trousse"), new Base("Lampe torche", 4, "lampe"),
            new Base("Eau potable", 20, "litre"));

    private final EvenementTraiteRepository traites;
    private final BesoinRepository besoins;
    private final ContributionRepository contributions;
    private final JournalEvenements evenements;
    private final Clock horloge;

    public TraitementEvenements(EvenementTraiteRepository traites, BesoinRepository besoins,
                                ContributionRepository contributions, JournalEvenements evenements, Clock horloge) {
        this.traites = traites;
        this.besoins = besoins;
        this.contributions = contributions;
        this.evenements = evenements;
        this.horloge = horloge;
    }

    /** @throws IllegalArgumentException when a required field is missing (the message is then dead-lettered) */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void traiter(String cle, EvenementCamping e) {
        if (e.eventId() == null || e.outingId() == null) {
            throw new IllegalArgumentException("eventId and outingId are required");
        }
        if (traites.existsById(e.eventId())) {
            return;
        }
        switch (cle) {
            case "outing.created" -> proposerListe(e);
            case "outing.changed" -> {
                if (e.data() != null && "ANNULEE".equals(e.data().get("statut"))) {
                    besoins.findBySortieIdOrderByNom(e.outingId()).forEach(BesoinMateriel::annuler);
                }
            }
            case "participant.left" -> retirerContributions(e);
            default -> throw new IllegalArgumentException("Unexpected routing key " + cle);
        }
        traites.save(new EvenementTraite(e.eventId(), LocalDateTime.now(horloge)));
    }

    private void proposerListe(EvenementCamping e) {
        if (e.organizerId() == null) {
            throw new IllegalArgumentException("organizerId is required");
        }
        LISTE_DE_BASE.forEach(b -> besoins.save(new BesoinMateriel(e.outingId(), e.organizerId(), b.nom(), null,
                b.quantite(), b.unite())));
    }

    private void retirerContributions(EvenementCamping e) {
        if (e.userId() == null) {
            throw new IllegalArgumentException("userId is required");
        }
        // lock the outing's needs, in a stable order, before reading: an API request may be changing them
        besoins.findBySortieIdOrderByNom(e.outingId()).stream().map(BesoinMateriel::getId).sorted()
                .forEach(besoins::verrouiller);
        List<ContributionMateriel> retirees = contributions.findByBesoinSortieIdAndUtilisateurIdAndStatut(
                e.outingId(), e.userId(), StatutContribution.ACCEPTEE);
        for (ContributionMateriel c : retirees) {
            c.retirer();
            c.getBesoin().actualiser(contributions.total(c.getBesoin().getId(), StatutContribution.ACCEPTEE));
            evenements.contributionModifiee(c, e.organizerId());
        }
    }
}
