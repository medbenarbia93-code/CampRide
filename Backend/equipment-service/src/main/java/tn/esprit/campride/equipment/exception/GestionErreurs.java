package tn.esprit.campride.equipment.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tn.esprit.campride.equipment.dto.Dtos.ErrorResponse;


import java.util.List;

@RestControllerAdvice
public class GestionErreurs extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GestionErreurs.class);

    @ExceptionHandler
    ResponseEntity<Object> metier(ErreurMetier e) {
        return reponse(e.getStatut(), e.getMessage(), List.of());
    }

    @ExceptionHandler
    ResponseEntity<Object> integrite(DataIntegrityViolationException e) {
        return reponse(HttpStatus.CONFLICT, "Conflit avec des données existantes", List.of());
    }

    @ExceptionHandler
    ResponseEntity<Object> concurrence(ConcurrencyFailureException e) {
        return reponse(HttpStatus.SERVICE_UNAVAILABLE, "Opération momentanément impossible, réessayez", List.of());
    }

    @ExceptionHandler
    ResponseEntity<Object> inattendue(Exception e, HttpServletRequest request) {
        log.error("Request failed: {}", request.getMethod(), e);
        return reponse(HttpStatus.INTERNAL_SERVER_ERROR, "Erreur interne", List.of());
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        return reponse(HttpStatus.BAD_REQUEST, "Requête invalide", ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " : " + error.getDefaultMessage()).sorted().toList());
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode statusCode, WebRequest request) {
        HttpStatus status = HttpStatus.valueOf(statusCode.value());
        return ResponseEntity.status(status).headers(headers).body(new ErrorResponse(status.name(),
                status.is4xxClientError() ? "Requête invalide" : "Erreur interne", List.of()));
    }

    private static ResponseEntity<Object> reponse(HttpStatus status, String message, List<String> details) {
        return ResponseEntity.status(status).body(new ErrorResponse(status.name(), message, details));
    }
}
