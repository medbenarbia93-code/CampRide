package tn.esprit.campride.equipment.controller;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import tn.esprit.campride.equipment.exception.ErreurMetier;

import java.util.UUID;

/** The caller is always the subject of the token, never a value of the request. */
final class Appelant {

    private Appelant() {
    }

    static UUID id(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ErreurMetier(HttpStatus.UNAUTHORIZED, "Identité invalide dans le jeton");
        }
    }
}
