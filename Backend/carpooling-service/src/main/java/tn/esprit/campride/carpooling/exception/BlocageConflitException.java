package tn.esprit.campride.carpooling.exception;

/** reservationId already used by a different, expired or non-active hold. */
public class BlocageConflitException extends RuntimeException {

    public BlocageConflitException(String message) {
        super(message);
    }
}
