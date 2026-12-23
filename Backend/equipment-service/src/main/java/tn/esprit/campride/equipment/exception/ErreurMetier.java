package tn.esprit.campride.equipment.exception;

import org.springframework.http.HttpStatus;

/** A refused request; the message is written for the user and returned as is. */
public class ErreurMetier extends RuntimeException {

    private final HttpStatus statut;

    public ErreurMetier(HttpStatus statut, String message) {
        super(message);
        this.statut = statut;
    }

    public HttpStatus getStatut() {
        return statut;
    }

    public static ErreurMetier requeteInvalide(String message) {
        return new ErreurMetier(HttpStatus.BAD_REQUEST, message);
    }

    public static ErreurMetier interdit(String message) {
        return new ErreurMetier(HttpStatus.FORBIDDEN, message);
    }

    public static ErreurMetier introuvable(String message) {
        return new ErreurMetier(HttpStatus.NOT_FOUND, message);
    }

    public static ErreurMetier conflit(String message) {
        return new ErreurMetier(HttpStatus.CONFLICT, message);
    }
}
