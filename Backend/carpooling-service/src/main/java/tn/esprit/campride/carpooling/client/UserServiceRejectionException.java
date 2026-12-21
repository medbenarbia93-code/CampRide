package tn.esprit.campride.carpooling.client;

/**
 * An outcome that says nothing about User Service's health: an unknown user, or our own OAuth configuration being
 * wrong. Listed in {@code ignore-exceptions}, so it counts neither as a failure nor as a success of the circuit.
 */
public class UserServiceRejectionException extends UserServiceException {

    public UserServiceRejectionException(Reason reason) {
        super(reason);
    }
}
