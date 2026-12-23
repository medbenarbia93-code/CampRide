package tn.esprit.campride.booking;

import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class BookingController {
    private final Bookings bookings;
    BookingController(Bookings bookings) { this.bookings = bookings; }

    record Request(@NotNull UUID trajetId, @Positive int nombrePlaces) {}

    private String member(Jwt jwt) {
        Map<String,Object> realm = jwt.getClaimAsMap("realm_access");
        if ("campride-web".equals(jwt.getClaimAsString("azp")) && realm != null
                && realm.get("roles") instanceof List<?> roles && roles.contains("MEMBRE")) {
            try { return UUID.fromString(jwt.getSubject()).toString(); }
            catch (IllegalArgumentException | NullPointerException ignored) { }
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    @PostMapping("/reservations")
    ResponseEntity<Bookings.Reservation> create(@AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Request body) {
        var result = bookings.create(member(jwt),key,body.trajetId(),body.nombrePlaces());
        return ResponseEntity.status(result.created() ? 201 : 200).body(result.reservation());
    }

    @GetMapping("/reservations/{id}")
    Bookings.Reservation get(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return bookings.owned(id.toString(),member(jwt));
    }

    @GetMapping("/utilisateurs/{id}/reservations")
    List<Bookings.Reservation> list(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        if (!id.toString().equals(member(jwt))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return bookings.list(id.toString());
    }

    @GetMapping("/reservations/{id}/historique")
    List<Bookings.Change> history(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return bookings.history(id.toString(),member(jwt));
    }

    @DeleteMapping("/reservations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        bookings.cancel(id.toString(),member(jwt));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> error(ResponseStatusException e) {
        var status = HttpStatus.valueOf(e.getStatusCode().value());
        return ResponseEntity.status(status).body(Map.of("code",status.name(),"message",status.getReasonPhrase()));
    }
}
