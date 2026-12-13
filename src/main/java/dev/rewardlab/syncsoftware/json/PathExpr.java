package dev.rewardlab.syncsoftware.json;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A path into an event body, written {@code $.a.b} (SPEC section 3).
 *
 * @param names the field names, outermost first
 */
public record PathExpr(List<String> names) {

    private static final Pattern PATH = Pattern.compile("\\$\\.[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*");

    /** True when the text is written as a path: it starts with {@code $.}. */
    public static boolean looksLikePath(String text) {
        return text.startsWith("$.");
    }

    /** Parses a path. Throws IllegalArgumentException when the text is not a valid path. */
    public static PathExpr parse(String text) {
        if (!PATH.matcher(text).matches()) {
            throw new IllegalArgumentException("not a valid path: " + text);
        }
        return new PathExpr(List.of(text.substring(2).split("\\.")));
    }

    /** The node at this path, or null when the body has no such field. A field with a JSON null is found. */
    public JsonNode find(JsonNode body) {
        JsonNode current = body;
        for (String name : names) {
            if (current == null || !current.isObject()) {
                return null;
            }
            current = current.get(name);
        }
        return current;
    }

    @Override
    public String toString() {
        return "$." + String.join(".", names);
    }
}
