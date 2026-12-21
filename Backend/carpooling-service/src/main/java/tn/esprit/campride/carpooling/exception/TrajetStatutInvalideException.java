package tn.esprit.campride.carpooling.exception;

/** The trip's current state (cancelled, completed, already departed) forbids the operation. */
public class TrajetStatutInvalideException extends RuntimeException {

    public TrajetStatutInvalideException(String message) {
        super(message);
    }
}
