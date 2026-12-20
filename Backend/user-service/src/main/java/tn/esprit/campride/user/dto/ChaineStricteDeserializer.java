package tn.esprit.campride.user.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;

import java.io.IOException;

/**
 * Accepts a JSON string or null, where Jackson would also turn a number or a boolean into text. Applied field by
 * field: the application's ObjectMapper keeps its usual behaviour.
 */
class ChaineStricteDeserializer extends StdDeserializer<String> {

    ChaineStricteDeserializer() {
        super(String.class);
    }

    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (parser.hasToken(JsonToken.VALUE_STRING)) {
            return parser.getText();
        }
        return (String) context.handleUnexpectedToken(String.class, parser);
    }
}
