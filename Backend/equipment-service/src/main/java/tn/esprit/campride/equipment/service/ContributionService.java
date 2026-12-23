package tn.esprit.campride.equipment.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tn.esprit.campride.equipment.client.Membre;
import tn.esprit.campride.equipment.dto.Dtos.ContributionRequest;
import tn.esprit.campride.equipment.dto.Dtos.ContributionResponse;
import tn.esprit.campride.equipment.entity.BesoinMateriel;
import tn.esprit.campride.equipment.entity.ContributionMateriel;
import tn.esprit.campride.equipment.enums.StatutBesoin;
import tn.esprit.campride.equipment.enums.StatutContribution;
import tn.esprit.campride.equipment.exception.ErreurMetier;
import tn.esprit.campride.equipment.messaging.JournalEvenements;
import tn.esprit.campride.equipment.repository.BesoinRepository;
import tn.esprit.campride.equipment.repository.ContributionRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A contribution is accepted at once if it fits in what remains. Camping is asked first, outside any transaction; the
 * need is then locked, so concurrent contributions cannot exceed the requirement.
 */
@Service
public class ContributionService {

    private final BesoinRepository besoins;
    private final ContributionRepository contributions;
    private final AccesSortie acces;
    private final JournalEvenements evenements;
    private final TransactionTemplate transaction;
    private final Clock horloge;

    public ContributionService(BesoinRepository besoins, ContributionRepository contributions, AccesSortie acces,
                               JournalEvenements evenements, PlatformTransactionManager transactions, Clock horloge) {
        this.besoins = besoins;
        this.contributions = contributions;
        this.acces = acces;
        this.evenements = evenements;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.horloge = horloge;
    }

    public ContributionResponse declarer(UUID besoinId, UUID appelant, ContributionRequest r) {
        Membre membre = acces.exigerParticipant(sortieDe(besoinId), appelant);
        return transaction.execute(etat -> {
            BesoinMateriel besoin = besoins.verrouiller(besoinId).orElseThrow(BesoinService::inconnu);
            exigerDeLaPlace(besoin, r.quantiteProposee(), 0);
            ContributionMateriel c = contributions.save(new ContributionMateriel(besoin, appelant,
                    r.quantiteProposee(), r.commentaire(), LocalDateTime.now(horloge)));
            appliquer(besoin, c, membre.organizerId());
            return ContributionResponse.de(c);
        });
    }

    public ContributionResponse modifier(UUID contributionId, UUID appelant, ContributionRequest r) {
        UUID besoinId = besoinDe(contributionId);
        Membre membre = acces.exigerParticipant(sortieDe(besoinId), appelant);
        return transaction.execute(etat -> {
            BesoinMateriel besoin = besoins.verrouiller(besoinId).orElseThrow(BesoinService::inconnu);
            ContributionMateriel c = active(contributionId, appelant);
            exigerDeLaPlace(besoin, r.quantiteProposee(), c.getQuantiteProposee());
            c.modifier(r.quantiteProposee(), r.commentaire());
            appliquer(besoin, c, membre.organizerId());
            return ContributionResponse.de(c);
        });
    }

    public void retirer(UUID contributionId, UUID appelant) {
        UUID besoinId = besoinDe(contributionId);
        Membre membre = acces.exigerParticipant(sortieDe(besoinId), appelant);
        transaction.executeWithoutResult(etat -> {
            BesoinMateriel besoin = besoins.verrouiller(besoinId).orElseThrow(BesoinService::inconnu);
            ContributionMateriel c = active(contributionId, appelant);
            c.retirer();
            appliquer(besoin, c, membre.organizerId());
        });
    }

    private void appliquer(BesoinMateriel besoin, ContributionMateriel c, UUID organisateurId) {
        besoin.actualiser(contributions.total(besoin.getId(), StatutContribution.ACCEPTEE));
        evenements.contributionModifiee(c, organisateurId);
    }

    private void exigerDeLaPlace(BesoinMateriel besoin, int demandee, int dejaLaSienne) {
        if (besoin.getStatut() == StatutBesoin.ANNULE) {
            throw ErreurMetier.conflit("Ce besoin est annulé");
        }
        long restant = besoin.getQuantiteRequise()
                - contributions.total(besoin.getId(), StatutContribution.ACCEPTEE) + dejaLaSienne;
        if (demandee > restant) {
            throw ErreurMetier.conflit("Quantité supérieure à ce qui reste à couvrir (" + Math.max(0, restant) + ")");
        }
    }

    private ContributionMateriel active(UUID id, UUID appelant) {
        ContributionMateriel c = contributions.findById(id)
                .filter(x -> x.getStatut() == StatutContribution.ACCEPTEE)
                .orElseThrow(ContributionService::inconnue);
        if (!c.getUtilisateurId().equals(appelant)) {
            throw ErreurMetier.interdit("Cette contribution n'est pas la vôtre");
        }
        return c;
    }

    private UUID sortieDe(UUID besoinId) {
        return besoins.findById(besoinId).map(BesoinMateriel::getSortieId).orElseThrow(BesoinService::inconnu);
    }

    private UUID besoinDe(UUID contributionId) {
        return contributions.besoinDe(contributionId).orElseThrow(ContributionService::inconnue);
    }

    private static ErreurMetier inconnue() {
        return ErreurMetier.introuvable("Contribution introuvable");
    }
}
