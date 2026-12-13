package dev.rewardlab.syncsoftware.it.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.json.Json;
import java.io.IOException;
import java.util.TreeMap;

/** One text form for each entry and state, so that tests compare content and not key order or spaces. */
public final class Canonical {

    private Canonical() {
    }

    /** One line of an append sink: the id, the key and the body. */
    public static String appendLine(String id, String key, String body) {
        return id + "|" + key + "|" + body(body);
    }

    /** One line of an apply sink: the key, the count, the sum and the canonical last body. */
    public static String applyLine(String key, long count, long sum, String last) {
        return key + "|" + count + "|" + sum + "|" + last;
    }

    /** The body text, with the top-level keys sorted and no spaces. */
    public static String body(String text) {
        try {
            return sorted(Json.parse(text));
        } catch (IOException malformed) {
            throw new IllegalStateException("not JSON: " + text, malformed);
        }
    }

    /** The object text, with the top-level keys sorted. */
    public static String sorted(JsonNode node) {
        TreeMap<String, JsonNode> fields = new TreeMap<>();
        node.fields().forEachRemaining(field -> fields.put(field.getKey(), field.getValue()));
        ObjectNode sorted = Json.newObject();
        fields.forEach(sorted::set);
        return sorted.toString();
    }
}
