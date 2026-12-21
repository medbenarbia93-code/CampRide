package tn.esprit.campride.user.exception;

import java.util.List;

/** The token lacks data that a profile needs. Carries claim names only, never their values. */
public class RevendicationsInvalidesException extends RuntimeException {

    private final List<String> revendications;

    public RevendicationsInvalidesException(List<String> revendications) {
        super("Invalid claims: " + revendications);
        this.revendications = List.copyOf(revendications);
    }

    public List<String> getRevendications() {
        return revendications;
    }
}
