package dev.rewardlab.syncsoftware.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;

/** JSON helpers. Jackson is not the client of a system, so every part of the program may use it. */
public final class Json {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private Json() {
    }

    public static ObjectNode newObject() {
        return MAPPER.createObjectNode();
    }

    /**
     * Parses a JSON object. Throws IOException when the text is not JSON,
     * and IllegalArgumentException when it is not an object.
     */
    public static ObjectNode parseObject(String text) throws IOException {
        JsonNode node = parse(text);
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("not a JSON object");
        }
        return (ObjectNode) node;
    }

    /** Parses any JSON value. Throws IOException when the text is not JSON. */
    public static JsonNode parse(String text) throws IOException {
        return MAPPER.readTree(text == null ? "" : text);
    }

    public static byte[] utf8(JsonNode node) {
        return node.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** True for a JSON integer that fits in a 64-bit signed integer. */
    public static boolean isLongInteger(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong();
    }

    /** JSON equality as SPEC section 4 defines it: the numbers 1 and 1.0 are equal. */
    public static boolean equal(JsonNode left, JsonNode right) {
        if (left.isNumber() && right.isNumber()) {
            return left.decimalValue().compareTo(right.decimalValue()) == 0;
        }
        if (left.isObject() && right.isObject()) {
            return sameFields(left, right);
        }
        if (left.isArray() && right.isArray()) {
            return sameItems(left, right);
        }
        return left.equals(right);
    }

    private static boolean sameFields(JsonNode left, JsonNode right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (Iterator<Map.Entry<String, JsonNode>> fields = left.fields(); fields.hasNext(); ) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode other = right.get(field.getKey());
            if (other == null || !equal(field.getValue(), other)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameItems(JsonNode left, JsonNode right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int index = 0; index < left.size(); index++) {
            if (!equal(left.get(index), right.get(index))) {
                return false;
            }
        }
        return true;
    }
}
