package tn.esprit.campride.user.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * The error body shared with the other CampRide services. {@code code} is only present where a caller has to
 * recognise the error ({@code USER_NOT_FOUND}).
 */
public record ErrorResponseDTO(Instant timestamp, int status, String error, String message, String path,
                               List<String> details, @JsonInclude(JsonInclude.Include.NON_NULL) String code) {

    public ErrorResponseDTO(Instant timestamp, int status, String error, String message, String path,
                            List<String> details) {
        this(timestamp, status, error, message, path, details, null);
    }
}
