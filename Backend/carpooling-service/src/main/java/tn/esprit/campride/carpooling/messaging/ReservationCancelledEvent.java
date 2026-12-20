package tn.esprit.campride.carpooling.messaging;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

/** Provisional contract (routing key {@code reservation.cancelled}); to be confirmed with Booking Service. */
public record ReservationCancelledEvent(UUID eventId, Instant occurredAt, UUID reservationId, UUID tripId,
                                        @JsonDeserialize(using = SeatCount.class) int nombrePlaces, String motif) {

    /** Only a positive JSON integer in int range: no coercion from decimals, strings or booleans, no default. */
    static final class SeatCount extends JsonDeserializer<Integer> {

        private static final String ERROR = "nombrePlaces must be a positive JSON integer";

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT
                    || parser.getNumberType() != JsonParser.NumberType.INT || parser.getIntValue() < 1) {
                throw JsonMappingException.from(parser, ERROR);
            }
            return parser.getIntValue();
        }

        /** Also reached when the property is missing. */
        @Override
        public Integer getNullValue(DeserializationContext context) throws JsonMappingException {
            throw JsonMappingException.from(context, ERROR);
        }
    }
}
