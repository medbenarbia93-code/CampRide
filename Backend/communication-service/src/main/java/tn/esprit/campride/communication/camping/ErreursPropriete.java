package tn.esprit.campride.communication.camping;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/** Error format of the shared contracts for the new errors only; older errors keep their format. */
@RestControllerAdvice
public class ErreursPropriete {

    @ExceptionHandler(RefusPropriete.class)
    ResponseEntity<Map<String, String>> refus(RefusPropriete e) {
        HttpStatus statut = HttpStatus.valueOf(e.getStatusCode().value());
        return ResponseEntity.status(statut).body(Map.of("code", statut.name(), "message", e.getReason()));
    }
}
