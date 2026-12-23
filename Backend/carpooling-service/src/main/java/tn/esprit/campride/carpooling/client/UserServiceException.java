package tn.esprit.campride.carpooling.client;

import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;

import java.util.concurrent.TimeoutException;

/**
 * Why a User Service lookup gave no usable answer. Carries the reason only, never a token, header, secret or payload,
 * so it is safe to log. Counted by the circuit breaker; see {@link UserServiceRejectionException} for what is not.
 */
public class UserServiceException extends RuntimeException {

    public enum Reason {
        /** Confirmed business answer: User Service does not know this subject. */
        USER_NOT_FOUND,
        // our OAuth configuration: retrying cannot help
        TOKEN_NOT_CONFIGURED, INVALID_CLIENT_CREDENTIALS, INVALID_SCOPE, TOKEN_REQUEST_REJECTED, INSUFFICIENT_SCOPE,
        // possibly transient
        TOKEN_ENDPOINT_TIMEOUT, TOKEN_ENDPOINT_UNAVAILABLE, INVALID_TOKEN_RESPONSE,
        SERVICE_TOKEN_REJECTED, ACCESS_DENIED,
        USER_SERVICE_UNAVAILABLE, INVALID_USER_SERVICE_RESPONSE, CALL_TIMEOUT, CIRCUIT_OPEN
    }

    private final Reason reason;

    public UserServiceException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    /** The reason behind whatever a call to the Feign client (and its circuit breaker) threw. */
    public static Reason reasonOf(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof UserServiceException e) {
                return e.reason;
            }
            if (t instanceof CallNotPermittedException) {
                return Reason.CIRCUIT_OPEN;
            }
            if (t instanceof TimeoutException) {
                return Reason.CALL_TIMEOUT;
            }
            if (t instanceof DecodeException) {
                return Reason.INVALID_USER_SERVICE_RESPONSE;
            }
        }
        return Reason.USER_SERVICE_UNAVAILABLE;
    }
}
