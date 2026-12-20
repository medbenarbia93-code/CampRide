package tn.esprit.campride.carpooling.messaging;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReservationCancelledEventTest {

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private ReservationCancelledEvent read(String members) throws Exception {
        return mapper.readValue("{\"motif\":\"m\"" + members + "}", ReservationCancelledEvent.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 57, Integer.MAX_VALUE})
    void acceptsPositiveIntegers(int seats) throws Exception {
        assertThat(read(",\"nombrePlaces\":" + seats).nombrePlaces()).isEqualTo(seats);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2.9", "2.0", "2e0", "\"2\"", "\"\"", "-2", "0", "null", "true", "false",
            "2147483648", "4294967298", "99999999999999999999", "[2]", "{}"})
    void rejectsAnythingElse(String value) {
        assertThatThrownBy(() -> read(",\"nombrePlaces\":" + value))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("nombrePlaces must be a positive");
    }

    @Test
    void rejectsAMissingValue() {
        assertThatThrownBy(() -> read(""))
                .isInstanceOf(JsonMappingException.class).hasMessageContaining("nombrePlaces must be a positive");
    }
}
