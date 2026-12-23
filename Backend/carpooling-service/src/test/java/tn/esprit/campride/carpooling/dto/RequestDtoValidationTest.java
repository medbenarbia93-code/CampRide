package tn.esprit.campride.carpooling.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Request DTO limits must mirror the database columns: DECIMAL(10,2) price, VARCHAR(255) text. */
class RequestDtoValidationTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    private static String text(int length) {
        return "a".repeat(length);
    }

    private static TrajetRequestDTO trip(String prix) {
        TrajetRequestDTO d = new TrajetRequestDTO();
        d.setVehiculeId(UUID.randomUUID());
        d.setDepart("Tunis");
        d.setDestination("Tabarka");
        d.setDateDepart(LocalDateTime.now().plusDays(1));
        d.setPrixParPlace(new BigDecimal(prix));
        d.setPlacesTotales(3);
        return d;
    }

    private static TrajetUpdateDTO update(String prix) {
        TrajetUpdateDTO d = new TrajetUpdateDTO();
        d.setPrixParPlace(new BigDecimal(prix));
        return d;
    }

    private static List<String> fields(Set<? extends ConstraintViolation<?>> violations) {
        return violations.stream().map(v -> v.getPropertyPath().toString()).sorted().toList();
    }

    @Test
    void priceBoundaries_areAccepted() {
        for (String ok : List.of("0", "0.00", "0.01", "12.50", "99999999.99", "99999999", "1E+7")) {
            assertThat(VALIDATOR.validate(trip(ok))).as(ok).isEmpty();
            assertThat(VALIDATOR.validate(update(ok))).as(ok).isEmpty();
        }
    }

    @Test
    void trailingDecimalZeros_areEquivalentAndNotRounded() {
        TrajetRequestDTO d = trip("12.5000");

        assertThat(VALIDATOR.validate(d)).isEmpty();
        assertThat(d.getPrixParPlace()).isEqualByComparingTo("12.50");
        assertThat(VALIDATOR.validate(trip("12.50000000000"))).isEmpty();
        assertThat(VALIDATOR.validate(trip("100.000000"))).isEmpty();
    }

    @Test
    void excessiveDecimalPrecision_isRejectedNotRounded() {
        for (String bad : List.of("12.501", "0.001", "99999999.999", "12.5000001")) {
            assertThat(fields(VALIDATOR.validate(trip(bad)))).as(bad).containsExactly("prixParPlace");
            assertThat(fields(VALIDATOR.validate(update(bad)))).as(bad).containsExactly("prixParPlace");
        }
    }

    @Test
    void excessiveIntegerPrecision_isRejected() {
        for (String bad : List.of("100000000.00", "100000000", "1E+8", "123456789.5", "100000000.0000")) {
            assertThat(fields(VALIDATOR.validate(trip(bad)))).as(bad).containsExactly("prixParPlace");
            assertThat(fields(VALIDATOR.validate(update(bad)))).as(bad).containsExactly("prixParPlace");
        }
    }

    @Test
    void existingMinimumPriceRuleIsPreserved() {
        assertThat(fields(VALIDATOR.validate(trip("-0.01")))).containsExactly("prixParPlace");
        assertThat(fields(VALIDATOR.validate(update("-1")))).containsExactly("prixParPlace");
        TrajetRequestDTO missing = trip("1");
        missing.setPrixParPlace(null);
        assertThat(fields(VALIDATOR.validate(missing))).containsExactly("prixParPlace");
    }

    @Test
    void jsonPrices_gothroughTheSameRules() throws Exception {
        TrajetUpdateDTO zeros = MAPPER.readValue("{\"prixParPlace\":12.5000}", TrajetUpdateDTO.class);
        assertThat(VALIDATOR.validate(zeros)).isEmpty();
        assertThat(zeros.getPrixParPlace()).isEqualByComparingTo("12.5");
        assertThat(VALIDATOR.validate(MAPPER.readValue("{\"prixParPlace\":12.501}", TrajetUpdateDTO.class)))
                .hasSize(1);
        assertThat(VALIDATOR.validate(MAPPER.readValue("{\"prixParPlace\":100000000.00}", TrajetUpdateDTO.class)))
                .hasSize(1);
    }

    @Test
    void tripTextBoundaries() {
        TrajetRequestDTO ok = trip("10");
        ok.setDepart(text(255));
        ok.setDestination(text(255));
        assertThat(VALIDATOR.validate(ok)).isEmpty();

        TrajetRequestDTO tooLong = trip("10");
        tooLong.setDepart(text(256));
        tooLong.setDestination(text(256));
        assertThat(fields(VALIDATOR.validate(tooLong))).containsExactly("depart", "destination");
    }

    @Test
    void stopAndVehicleTextBoundaries() {
        EtapeRequestDTO stop = new EtapeRequestDTO();
        stop.setOrdre(1);
        stop.setHeurePassage(LocalDateTime.now().plusDays(1));
        stop.setVille(text(255));
        assertThat(VALIDATOR.validate(stop)).isEmpty();
        stop.setVille(text(256));
        assertThat(fields(VALIDATOR.validate(stop))).containsExactly("ville");

        TrajetRequestDTO withStop = trip("10");
        withStop.getEtapes().add(stop); // stops are validated through the trip (@Valid cascade)
        assertThat(fields(VALIDATOR.validate(withStop))).containsExactly("etapes[0].ville");

        VehiculeRequestDTO v = new VehiculeRequestDTO();
        v.setMarque(text(100)); // VARCHAR(100)
        v.setModele(text(100)); // VARCHAR(100)
        v.setPlaque(text(50)); // VARCHAR(50)
        v.setPlaces(4);
        assertThat(VALIDATOR.validate(v)).isEmpty();
        v.setMarque(text(101));
        v.setModele(text(101));
        v.setPlaque(text(51));
        assertThat(fields(VALIDATOR.validate(v))).containsExactly("marque", "modele", "plaque");
    }

    @Test
    void requiredTextFields_stillRejectBlankAndMissing() {
        TrajetRequestDTO blank = trip("10");
        blank.setDepart("   ");
        blank.setDestination(null);
        assertThat(fields(VALIDATOR.validate(blank))).containsExactly("depart", "destination");
        assertThat(fields(VALIDATOR.validate(new VehiculeRequestDTO()))).contains("marque", "modele", "plaque");
    }

    @Test
    void partialUpdates_keepNullSemantics() {
        assertThat(VALIDATOR.validate(new TrajetUpdateDTO())).isEmpty(); // nothing to change is valid

        TrajetUpdateDTO onlyDepart = new TrajetUpdateDTO();
        onlyDepart.setDepart(text(255));
        assertThat(VALIDATOR.validate(onlyDepart)).isEmpty();
        assertThat(onlyDepart.getPrixParPlace()).isNull();

        TrajetUpdateDTO tooLong = new TrajetUpdateDTO();
        tooLong.setDepart(text(256));
        tooLong.setDestination(text(256));
        assertThat(fields(VALIDATOR.validate(tooLong))).containsExactly("depart", "destination");

        TrajetUpdateDTO blank = new TrajetUpdateDTO();
        blank.setDepart("  ");
        assertThat(fields(VALIDATOR.validate(blank))).containsExactly("depart"); // existing rule kept
    }
}
