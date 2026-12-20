package tn.esprit.campride.user.dto;

import java.time.Instant;
import java.util.List;

/** The error body shared with the other CampRide services. */
public record ErrorResponseDTO(Instant timestamp, int status, String error, String message, String path,
                               List<String> details) {
}
