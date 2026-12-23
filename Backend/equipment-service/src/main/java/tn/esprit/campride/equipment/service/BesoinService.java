package tn.esprit.campride.equipment.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tn.esprit.campride.equipment.dto.Dtos.BesoinRequest;
import tn.esprit.campride.equipment.dto.Dtos.BesoinResponse;
import tn.esprit.campride.equipment.dto.Dtos.ContributionResponse;
import tn.esprit.campride.equipment.entity.BesoinMateriel;
import tn.esprit.campride.equipment.entity.ContributionMateriel;
import tn.esprit.campride.equipment.enums.StatutBesoin;
import tn.esprit.campride.equipment.enums.StatutContribution;
import tn.esprit.campride.equipment.exception.ErreurMetier;
import tn.esprit.campride.equipment.repository.BesoinRepository;
import tn.esprit.campride.equipment.repository.ContributionRepository;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class BesoinService {

    private final BesoinRepository besoins;
    private final ContributionRepository contributions;
    private final AccesSortie acces;
    private final TransactionTemplate transaction;

    public BesoinService(BesoinRepository besoins, ContributionRepository contributions, AccesSortie acces,
                         PlatformTransactionManager transactions) {
        this.besoins = besoins;
        this.contributions = contributions;
        this.acces = acces;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public BesoinResponse ajouter(UUID sortieId, UUID appelant, BesoinRequest r) {
        acces.exigerOrganisateur(sortieId, appelant); // outside the transaction: network call
        return transaction.execute(etat -> BesoinResponse.de(besoins.save(new BesoinMateriel(sortieId, appelant,
                r.nom().strip(), r.description(), r.quantiteRequise(), r.unite().strip())), 0, List.of()));
    }

    /** Stays available while Camping Service is down. */
    @Transactional(readOnly = true)
    public List<BesoinResponse> lister(UUID sortieId, UUID appelant, boolean restantsSeulement) {
        List<BesoinMateriel> liste = besoins.findBySortieIdOrderByNom(sortieId);
        Map<UUID, List<ContributionMateriel>> parBesoin = liste.isEmpty() ? Map.of() : contributions
                .findByBesoinIdInOrderByCreatedAt(liste.stream().map(BesoinMateriel::getId).toList()).stream()
                .filter(c -> c.getStatut() == StatutContribution.ACCEPTEE)
                .collect(Collectors.groupingBy(c -> c.getBesoin().getId()));
        return liste.stream()
                .filter(b -> !restantsSeulement || b.getStatut() == StatutBesoin.OUVERT)
                .map(b -> {
                    List<ContributionMateriel> toutes = parBesoin.getOrDefault(b.getId(), List.of());
                    boolean organisateur = appelant.equals(b.getOrganisateurId());
                    return BesoinResponse.de(b,
                            toutes.stream().mapToLong(ContributionMateriel::getQuantiteProposee).sum(),
                            toutes.stream().filter(c -> organisateur || appelant.equals(c.getUtilisateurId()))
                                    .map(ContributionResponse::de).toList());
                })
                .toList();
    }

    public void supprimer(UUID besoinId, UUID appelant) {
        UUID sortieId = besoins.findById(besoinId).map(BesoinMateriel::getSortieId)
                .orElseThrow(BesoinService::inconnu);
        acces.exigerOrganisateur(sortieId, appelant);
        transaction.executeWithoutResult(etat -> {
            BesoinMateriel besoin = besoins.verrouiller(besoinId).orElseThrow(BesoinService::inconnu);
            if (contributions.existsByBesoinIdAndStatut(besoinId, StatutContribution.ACCEPTEE)) {
                throw ErreurMetier.conflit("Ce besoin a des contributions actives");
            }
            contributions.deleteAll(contributions.findByBesoinIdInOrderByCreatedAt(List.of(besoinId)));
            besoins.delete(besoin);
        });
    }

    static ErreurMetier inconnu() {
        return ErreurMetier.introuvable("Besoin introuvable");
    }
}
