package tn.esprit.campride.carpooling.exception;

/** A reservation event that cannot be applied (invalid, inconsistent or too late): retried, then dead-lettered. */
public class EvenementReservationRejeteException extends RuntimeException {
    public EvenementReservationRejeteException(String message) {
        super(message);
    }
}
