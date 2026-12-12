package de.pitpath.sitevisit.requests;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;

public record ChecklistDraftRequest(
        @NotBlank(message = "Describe the checklist you need.")
        @Size(max = 12000, message = "Use at most 12,000 characters for the description.")
        @JsonDeserialize(using = PromptDeserializer.class)
        String prompt
) {
    public static final class PromptDeserializer extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                return context.reportInputMismatch(String.class, "prompt must be a string");
            }
            return parser.getText();
        }
    }
}
