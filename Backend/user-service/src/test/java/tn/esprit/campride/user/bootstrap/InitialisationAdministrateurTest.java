package tn.esprit.campride.user.bootstrap;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.transaction.PlatformTransactionManager;
import tn.esprit.campride.user.repository.AttributionRoleRepository;
import tn.esprit.campride.user.repository.InitialisationAdminRepository;
import tn.esprit.campride.user.repository.JournalAdministrationRepository;
import tn.esprit.campride.user.repository.RoleRepository;
import tn.esprit.campride.user.repository.UtilisateurRepository;
import tn.esprit.campride.user.service.VerrouAdministration;

/** Configuration only; everything that touches a database is in {@code MySqlAdminBootstrapIT}. */
class InitialisationAdministrateurTest {

    private final InitialisationAdminRepository initialisations = mock(InitialisationAdminRepository.class);
    private final UtilisateurRepository utilisateurs = mock(UtilisateurRepository.class);
    private final RoleRepository roles = mock(RoleRepository.class);
    private final AttributionRoleRepository attributions = mock(AttributionRoleRepository.class);
    private final JournalAdministrationRepository journal = mock(JournalAdministrationRepository.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);

    private InitialisationAdministrateur avec(String subject) {
        return new InitialisationAdministrateur(subject, initialisations, utilisateurs, roles, attributions,
                new VerrouAdministration(initialisations, utilisateurs, attributions), journal, transactions);
    }

    @Test
    void whenUnsetNoProfileOrRoleIsTouched() {
        avec("").run(new DefaultApplicationArguments());

        verify(initialisations).findWithLockById(1); // only to close a pending marker
        verifyNoInteractions(utilisateurs, roles, attributions, journal);
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "admin@campride.test", "not-a-uuid", "1-2-3-4-5",
            "00000000000040008000000000000001", "00000000-0000-4000-8000-00000000000A",
            " 00000000-0000-4000-8000-000000000001", "00000000-0000-4000-8000-000000000001\n",
            "{00000000-0000-4000-8000-000000000001}"})
    void refusesAnythingButACanonicalUuidWithoutRepeatingIt(String subject) {
        assertThatThrownBy(() -> avec(subject))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("user.bootstrap.admin-subject (USER_BOOTSTRAP_ADMIN_SUBJECT) must be a canonical "
                        + "lowercase UUID, or unset")
                .hasNoCause();
    }
}
