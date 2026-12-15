package tn.esprit.campride.communication.web;

import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/** Identité de l'appelant : le "sub" du JWT Keycloak (UUID, lié au profil du User Service). */
final class CurrentUser {

    private CurrentUser() {
    }

    static UUID id(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
