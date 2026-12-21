package tn.esprit.campride.user.dto;

import tn.esprit.campride.user.entity.Utilisateur;
import tn.esprit.campride.user.enums.CodeRole;
import tn.esprit.campride.user.enums.StatutUtilisateur;

import java.util.List;
import java.util.UUID;

/** A profile as shown to its owner. The internal id is deliberately absent. */
public record ProfilResponseDTO(UUID keycloakSubject, String prenom, String nom, String email, String telephone,
                                StatutUtilisateur statut, List<CodeRole> roles) {

    public static ProfilResponseDTO de(Utilisateur utilisateur, List<CodeRole> roles) {
        return new ProfilResponseDTO(utilisateur.getKeycloakSubject(), utilisateur.getPrenom(), utilisateur.getNom(),
                utilisateur.getEmail(), utilisateur.getTelephone(), utilisateur.getStatut(), List.copyOf(roles));
    }
}
