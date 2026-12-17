package tn.esprit.campride.carpooling.exception;

/** Driver is suspended, lacks the CONDUCTEUR role or does not match the authenticated identity. */
public class ConducteurNonEligibleException extends OperationNonAutoriseeException {

    public ConducteurNonEligibleException(String message) {
        super(message);
    }
}
