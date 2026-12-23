package tn.esprit.campride.carpooling.exception;

import java.util.UUID;

public class VehiculeNotFoundException extends RuntimeException {

    public VehiculeNotFoundException(UUID id) {
        super("Vehicule introuvable : " + id);
    }
}
