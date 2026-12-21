package tn.esprit.campride.carpooling.exception;

/** User Service could not provide a usable answer (outage, timeout, open circuit, bad response). */
public class ServiceUtilisateurIndisponibleException extends RuntimeException {

    public ServiceUtilisateurIndisponibleException(String message, Throwable cause) {
        super(message, cause);
    }
}
