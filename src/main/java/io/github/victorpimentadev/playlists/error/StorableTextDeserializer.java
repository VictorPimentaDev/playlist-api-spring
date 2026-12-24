package io.github.victorpimentadev.playlists.error;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.deser.std.StringDeserializer;
import java.io.IOException;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.jackson.JsonComponent;

/**
 * PostgreSQL cannot store NUL or unpaired surrogates, and the driver fails on them with a server error.
 * Refuses them while parsing instead, as a 400. The message omits the value, which could be a password.
 */
@JsonComponent
class StorableTextDeserializer extends StringDeserializer {

    @Serial
    private static final long serialVersionUID = 1L;

    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        String text = super.deserialize(parser, context);
        if (text != null && (text.indexOf('\0') >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(text))) {
            throw JsonMappingException.from(parser, "Text contains characters that cannot be stored");
        }
        return text;
    }
}
