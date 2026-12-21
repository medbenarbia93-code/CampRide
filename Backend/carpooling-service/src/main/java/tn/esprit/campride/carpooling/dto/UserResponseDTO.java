package tn.esprit.campride.carpooling.dto;

import java.util.List;

/** Provisional projection of User Service's user payload (contract not yet confirmed). */
public class UserResponseDTO {

    private String keycloakSubject;
    private String statut;
    private List<String> roles;

    /** Whether every field needed to decide on a driver is there. */
    public boolean estComplet() {
        return keycloakSubject != null && !keycloakSubject.isBlank()
                && statut != null && !statut.isBlank() && roles != null;
    }

    public String getKeycloakSubject() { return keycloakSubject; }
    public void setKeycloakSubject(String keycloakSubject) { this.keycloakSubject = keycloakSubject; }
    public String getStatut() { return statut; }
    public void setStatut(String statut) { this.statut = statut; }
    public List<String> getRoles() { return roles; }
    public void setRoles(List<String> roles) { this.roles = roles; }
}
