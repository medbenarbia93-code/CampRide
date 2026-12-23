package tn.esprit.campride.user.exception;

/** A business rule forbids the change. The message is one of the service's own fixed sentences. */
public class RegleDeRoleException extends RuntimeException {

    public RegleDeRoleException(String message) {
        super(message);
    }
}
