package dev.rewardlab.syncsoftware.config;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rewardlab.syncsoftware.spec.MapField;
import dev.rewardlab.syncsoftware.json.PathExpr;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads the {@code where}, {@code key} and {@code map} keys (SPEC section 3, error 8). */
final class StepParser {

    private StepParser() {
    }

    static PathExpr path(String text, String where) {
        try {
            return PathExpr.parse(text);
        } catch (IllegalArgumentException invalid) {
            throw new ConfigException(where + ": " + invalid.getMessage(), invalid);
        }
    }

    static Map<PathExpr, JsonNode> conditions(JsonNode node, String where) {
        Map<PathExpr, JsonNode> conditions = new LinkedHashMap<>();
        if (node == null) {
            return conditions;
        }
        Fields.object(node, where).fields().forEachRemaining(
                field -> conditions.put(path(field.getKey(), where), field.getValue()));
        return conditions;
    }

    static PathExpr key(String text, String where) {
        return text == null ? null : path(text, where);
    }

    static List<MapField> map(JsonNode node, String where) {
        List<MapField> fields = new ArrayList<>();
        Fields.object(node, where).fields().forEachRemaining(entry -> fields.add(
                mapField(entry.getKey(), entry.getValue(), where + "." + entry.getKey())));
        return fields;
    }

    private static MapField mapField(String name, JsonNode value, String where) {
        if (value.isTextual() && PathExpr.looksLikePath(value.asText())) {
            return new MapField(name, path(value.asText(), where), null);
        }
        return new MapField(name, null, value);
    }
}
