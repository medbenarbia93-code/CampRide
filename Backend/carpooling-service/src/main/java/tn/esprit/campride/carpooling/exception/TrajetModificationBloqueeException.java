package tn.esprit.campride.carpooling.exception;

/** The trip has confirmed or unexpired held seats, so its route, schedule, vehicle or price cannot change. */
public class TrajetModificationBloqueeException extends RuntimeException {

    public TrajetModificationBloqueeException(String message) {
        super(message);
    }
}
