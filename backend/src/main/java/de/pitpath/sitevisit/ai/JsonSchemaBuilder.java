package de.pitpath.sitevisit.ai;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Helper for building OpenAI Structured Outputs strict JSON schemas
 * (additionalProperties=false, all properties required).
 */
public final class JsonSchemaBuilder {

    private JsonSchemaBuilder() {}

    public static Map<String, Object> str() {
        return Map.of("type", "string");
    }

    public static Map<String, Object> nullableStr() {
        return Map.of("type", List.of("string", "null"));
    }

    public static Map<String, Object> strEnum(String... values) {
        return Map.of("type", "string", "enum", List.of(values));
    }

    public static Map<String, Object> bool() {
        return Map.of("type", "boolean");
    }

    public static Map<String, Object> integer() {
        return Map.of("type", "integer");
    }

    public static Map<String, Object> nullableInteger() {
        return Map.of("type", List.of("integer", "null"));
    }

    public static Map<String, Object> number() {
        return Map.of("type", "number");
    }

    public static Map<String, Object> array(Map<String, Object> itemSchema) {
        return Map.of("type", "array", "items", itemSchema);
    }

    public static ObjBuilder obj() {
        return new ObjBuilder();
    }

    public static final class ObjBuilder {
        private final Map<String, Object> props = new LinkedHashMap<>();

        public ObjBuilder prop(String name, Map<String, Object> schema) {
            props.put(name, schema);
            return this;
        }

        public Map<String, Object> build() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("type", "object");
            out.put("properties", props);
            out.put("required", List.copyOf(props.keySet()));
            out.put("additionalProperties", false);
            return out;
        }
    }
}
