package tn.esprit.campride.carpooling.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import tn.esprit.campride.carpooling.client.UserServiceClient;
import tn.esprit.campride.carpooling.dto.UserResponseDTO;
import tn.esprit.campride.carpooling.exception.ConducteurNonEligibleException;
import tn.esprit.campride.carpooling.exception.ServiceUtilisateurIndisponibleException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DriverVerificationServiceTest {

    private final UserServiceClient client = mock(UserServiceClient.class);
    private final DriverVerificationService service = new DriverVerificationService(client);
    private final UUID id = UUID.randomUUID();

    private UserResponseDTO user(String subject, String statut, List<String> roles) {
        UserResponseDTO u = new UserResponseDTO();
        u.setKeycloakSubject(subject);
        u.setStatut(statut);
        u.setRoles(roles);
        return u;
    }

    @Test
    void activeDriverWithRolePasses() {
        doReturn(user(id.toString(), "ACTIF", List.of("MEMBRE", "CONDUCTEUR"))).when(client).getUtilisateur(id);
        assertThatCode(() -> service.verifierConducteurActif(id)).doesNotThrowAnyException();
    }

    @Test
    void suspendedMissingRoleOrMismatchedIdentityIsIneligible() {
        doReturn(user(id.toString(), "SUSPENDU", List.of("CONDUCTEUR"))).when(client).getUtilisateur(id);
        assertThatThrownBy(() -> service.verifierConducteurActif(id)).isInstanceOf(ConducteurNonEligibleException.class);

        doReturn(user(id.toString(), "ACTIF", List.of("MEMBRE"))).when(client).getUtilisateur(id);
        assertThatThrownBy(() -> service.verifierConducteurActif(id)).isInstanceOf(ConducteurNonEligibleException.class);

        doReturn(user(UUID.randomUUID().toString(), "ACTIF", List.of("CONDUCTEUR"))).when(client).getUtilisateur(id);
        assertThatThrownBy(() -> service.verifierConducteurActif(id)).isInstanceOf(ConducteurNonEligibleException.class);
    }

    @Test
    void outageOrInvalidResponseNeverAssumesEligibility() {
        when(client.getUtilisateur(id)).thenThrow(new IllegalStateException("down"));
        assertThatThrownBy(() -> service.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);

        doReturn(null).when(client).getUtilisateur(id);
        assertThatThrownBy(() -> service.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);

        doReturn(user(id.toString(), null, List.of("CONDUCTEUR"))).when(client).getUtilisateur(id);
        assertThatThrownBy(() -> service.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);

        doReturn(user(id.toString(), "ACTIF", null)).when(client).getUtilisateur(id);
        assertThatThrownBy(() -> service.verifierConducteurActif(id))
                .isInstanceOf(ServiceUtilisateurIndisponibleException.class);
    }
}
