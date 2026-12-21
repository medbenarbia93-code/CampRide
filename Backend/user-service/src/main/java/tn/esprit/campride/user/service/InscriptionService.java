package tn.esprit.campride.user.service;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tn.esprit.campride.user.dto.ProfilResponseDTO;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.exception.EmailNonVerifieException;
import tn.esprit.campride.user.exception.ProfilDejaExistantException;
import tn.esprit.campride.user.exception.RevendicationsInvalidesException;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;
import tn.esprit.campride.user.security.IdentiteUtilisateur;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Creates the profile of a signed-in person, with the {@code MEMBRE} role and nothing else, whatever the token
 * claims. Profile and assignment are written in one transaction.
 */
@Service
public class InscriptionService {

    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+");

    private final UtilisateurRepository utilisateurs;
    private final RoleRepository roles;
    private final AttributionRoleRepository attributions;
    private final TransactionTemplate transaction;

    public InscriptionService(UtilisateurRepository utilisateurs, RoleRepository roles,
                              AttributionRoleRepository attributions, PlatformTransactionManager transactions) {
        this.utilisateurs = utilisateurs;
        this.roles = roles;
        this.attributions = attributions;
        this.transaction = new TransactionTemplate(transactions);
    }

    /** @param telephone optional, already validated */
    public ProfilResponseDTO inscrire(IdentiteUtilisateur identite, String telephone) {
        if (!identite.emailVerifie()) {
            throw new EmailNonVerifieException();
        }
        Utilisateur utilisateur = nouveauProfil(identite, telephone);
        try {
            transaction.executeWithoutResult(status -> enregistrer(utilisateur));
        } catch (DataIntegrityViolationException e) {
            // a concurrent registration won between the check and the insert: the unique constraints are the
            // final safeguard. Looked up after the rollback; any other violation is a real error.
            if (existe(utilisateur)) {
                throw new ProfilDejaExistantException();
            }
            throw e;
        }
        return ProfilResponseDTO.de(utilisateur, List.of(CodeRole.MEMBRE));
    }

    private void enregistrer(Utilisateur utilisateur) {
        if (existe(utilisateur)) {
            throw new ProfilDejaExistantException();
        }
        Role membre = roles.findByCode(CodeRole.MEMBRE)
                .orElseThrow(() -> new IllegalStateException("The MEMBRE role is missing from user_db"));
        utilisateurs.saveAndFlush(utilisateur);
        attributions.saveAndFlush(new AttributionRole(utilisateur, membre));
    }

    private boolean existe(Utilisateur utilisateur) {
        return utilisateurs.existsByKeycloakSubject(utilisateur.getKeycloakSubject())
                || utilisateurs.existsByEmail(utilisateur.getEmail());
    }

    /** Checks the claims against what the columns can hold, before anything is written. */
    private static Utilisateur nouveauProfil(IdentiteUtilisateur identite, String telephone) {
        List<String> invalides = new ArrayList<>();
        String email = valeur("email", identite.email(), 255, invalides);
        if (email != null && !EMAIL.matcher(email).matches()) {
            invalides.add("email");
        }
        String prenom = valeur("given_name", identite.prenom(), 100, invalides);
        String nom = valeur("family_name", identite.nom(), 100, invalides);
        if (!invalides.isEmpty()) {
            throw new RevendicationsInvalidesException(invalides);
        }
        Utilisateur utilisateur = new Utilisateur(identite.subject(), prenom, nom, email);
        utilisateur.setTelephone(telephone);
        return utilisateur;
    }

    private static String valeur(String revendication, String brute, int longueurMax, List<String> invalides) {
        String valeur = brute == null ? "" : brute.strip();
        if (valeur.isEmpty() || valeur.length() > longueurMax) {
            invalides.add(revendication);
            return null;
        }
        return valeur;
    }
}
