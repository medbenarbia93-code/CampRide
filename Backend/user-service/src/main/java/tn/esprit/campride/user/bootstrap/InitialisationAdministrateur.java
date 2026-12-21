package tn.esprit.campride.user.bootstrap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tn.esprit.campride.user.entity.AttributionRole;
import tn.esprit.campride.user.entity.InitialisationAdmin;
import tn.esprit.campride.user.entity.JournalAdministration;
import tn.esprit.campride.user.entity.Role;
import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.InitialisationAdminRepository;
import tn.esprit.campride.user.repository.JournalAdministrationRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;
import tn.esprit.campride.user.security.Uuids;
import tn.esprit.campride.user.service.VerrouAdministration;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Gives the first administrator their role, once in the life of the database. Opt-in: nothing is ever granted unless
 * {@code user.bootstrap.admin-subject} (USER_BOOTSTRAP_ADMIN_SUBJECT) names the Keycloak subject of an existing,
 * active profile. Set or not, a startup that finds an administrator closes a still pending initialization. Runs after
 * the migrations, on startup only: there is no endpoint. Writes to user_db only.
 *
 * <p>Logs never carry the subject or anything else about the person.
 */
@Component
public class InitialisationAdministrateur implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(InitialisationAdministrateur.class);

    private enum Resultat { ACCORDE, DEJA_INITIALISE, ADMINISTRATEUR_EXISTANT, PROFIL_INELIGIBLE, MARQUEUR_ABSENT }

    private final UUID sujet; // null: disabled
    private final InitialisationAdminRepository initialisations;
    private final UtilisateurRepository utilisateurs;
    private final RoleRepository roles;
    private final AttributionRoleRepository attributions;
    private final VerrouAdministration verrou;
    private final JournalAdministrationRepository journal;
    private final TransactionTemplate transaction;

    public InitialisationAdministrateur(@Value("${user.bootstrap.admin-subject:}") String sujet,
                                        InitialisationAdminRepository initialisations,
                                        UtilisateurRepository utilisateurs, RoleRepository roles,
                                        AttributionRoleRepository attributions, VerrouAdministration verrou,
                                        JournalAdministrationRepository journal,
                                        PlatformTransactionManager transactions) {
        this.sujet = lire(sujet);
        this.initialisations = initialisations;
        this.utilisateurs = utilisateurs;
        this.roles = roles;
        this.attributions = attributions;
        this.verrou = verrou;
        this.journal = journal;
        this.transaction = new TransactionTemplate(transactions);
    }

    /** Fails startup on anything but the canonical lowercase form. The rejected value is never repeated. */
    private static UUID lire(String valeur) {
        if (valeur.isEmpty()) {
            return null;
        }
        return Uuids.parse(valeur)
                .filter(uuid -> uuid.toString().equals(valeur))
                .orElseThrow(() -> new IllegalStateException("user.bootstrap.admin-subject "
                        + "(USER_BOOTSTRAP_ADMIN_SUBJECT) must be a canonical lowercase UUID, or unset"));
    }

    @Override
    public void run(ApplicationArguments args) {
        if (sujet == null) {
            fermerSiAdministrateurExiste();
            return;
        }
        Resultat resultat = enTransaction(this::initialiser);
        switch (resultat) {
            case ACCORDE -> log.warn("Administrator bootstrap: ADMINISTRATEUR granted to the configured profile; "
                    + "the initialization is consumed. Unset USER_BOOTSTRAP_ADMIN_SUBJECT and assign the "
                    + "ADMINISTRATEUR realm role in Keycloak.");
            case ADMINISTRATEUR_EXISTANT -> log.warn("Administrator bootstrap: an administrator assignment already "
                    + "exists; nothing was granted and the initialization is consumed.");
            case DEJA_INITIALISE -> log.warn("Administrator bootstrap: already initialized, nothing was granted. "
                    + "Unset USER_BOOTSTRAP_ADMIN_SUBJECT.");
            case PROFIL_INELIGIBLE -> log.warn("Administrator bootstrap: the configured subject has no ACTIF "
                    + "profile; nothing was changed. Register or reactivate it, then restart.");
            case MARQUEUR_ABSENT -> log.error("Administrator bootstrap: the initialisation_admin row is missing; "
                    + "nothing was granted. See the recovery procedure in the README.");
        }
    }

    private void fermerSiAdministrateurExiste() {
        switch (enTransaction(verrou::verrouiller)) {
            case FERME -> log.warn("Administrator bootstrap: an administrator assignment already exists; the "
                    + "pending initialization is consumed.");
            case ABSENT -> log.error("Administrator bootstrap: the initialisation_admin row is missing; roles "
                    + "cannot be changed. See the recovery procedure in the README.");
            case INCHANGE -> { }
        }
    }

    private <T> T enTransaction(Supplier<T> action) {
        try {
            return transaction.execute(status -> action.get());
        } catch (RuntimeException e) {
            // the type only: a database message may quote row values
            throw new IllegalStateException("Administrator bootstrap failed, nothing was committed ("
                    + e.getClass().getSimpleName() + ")");
        }
    }

    /** One transaction. The marker is locked before anything is checked. */
    private Resultat initialiser() {
        Optional<InitialisationAdmin> marqueur = initialisations.findWithLockById(InitialisationAdmin.ID);
        if (marqueur.isEmpty()) {
            return Resultat.MARQUEUR_ABSENT;
        }
        if (marqueur.get().estConsommee()) {
            return Resultat.DEJA_INITIALISE;
        }
        if (attributions.existsByRoleCode(CodeRole.ADMINISTRATEUR)) { // suspended holders count too
            marqueur.get().consommer();
            return Resultat.ADMINISTRATEUR_EXISTANT;
        }
        // locked as well: the profile cannot be suspended between this check and the commit
        Optional<Utilisateur> profil = utilisateurs.findWithLockByKeycloakSubject(sujet)
                .filter(utilisateur -> utilisateur.getStatut() == StatutUtilisateur.ACTIF);
        if (profil.isEmpty()) {
            return Resultat.PROFIL_INELIGIBLE;
        }
        Role administrateur = roles.findByCode(CodeRole.ADMINISTRATEUR)
                .orElseThrow(() -> new IllegalStateException("The ADMINISTRATEUR role is missing from user_db"));
        attributions.saveAndFlush(new AttributionRole(profil.get(), administrateur));
        journal.saveAndFlush(JournalAdministration.initialisationAdministrateur(profil.get().getId()));
        marqueur.get().consommer();
        return Resultat.ACCORDE;
    }
}
