package tn.esprit.campride.communication.camping;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Refusal of a manual conversation creation, answered as {code, message}. */
public class RefusPropriete extends ResponseStatusException {

    RefusPropriete(HttpStatus statut, String message) {
        super(statut, message);
    }
}
