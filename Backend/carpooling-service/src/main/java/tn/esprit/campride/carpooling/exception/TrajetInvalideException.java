package tn.esprit.campride.carpooling.exception;

/** A business rule on trip data is violated (capacity, dates, stops, route). */
public class TrajetInvalideException extends RuntimeException {

    public TrajetInvalideException(String message) {
        super(message);
    }
}
