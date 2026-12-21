package tn.esprit.campride.carpooling.exception;

import java.util.UUID;

public class TrajetNotFoundException extends RuntimeException {

    public TrajetNotFoundException(UUID id) {
        super("Trajet introuvable : " + id);
    }
}
