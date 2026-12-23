package tn.esprit.campride.carpooling.dto;

import java.time.Instant;
import java.util.List;

public record ErrorResponseDTO(Instant timestamp, int status, String error, String message, String path,
                               List<String> details) {
}
