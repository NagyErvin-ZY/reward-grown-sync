package dev.rewardlab.syncsoftware.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Iterator;
import java.util.Set;

/** Typed reads of the YAML tree. Each method names the place of the value in its message. */
final class Fields {

    private Fields() {
    }

    static ObjectNode object(JsonNode node, String where) {
        if (node == null || !node.isObject()) {
            throw new ConfigException(where + " must be a mapping");
        }
        return (ObjectNode) node;
    }

    static ObjectNode requiredObject(ObjectNode parent, String where, String key) {
        JsonNode node = parent.get(key);
        if (node == null) {
            throw new ConfigException(where + ": the key " + key + " is missing");
        }
        return object(node, where + "." + key);
    }

    static ObjectNode optionalObject(ObjectNode parent, String where, String key) {
        JsonNode node = parent.get(key);
        return node == null ? null : object(node, where + "." + key);
    }

    static void onlyKeys(ObjectNode node, String where, Set<String> allowed) {
        for (Iterator<String> names = node.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            if (!allowed.contains(name)) {
                throw new ConfigException(where + ": the key " + name + " is not known");
            }
        }
    }

    static String required(ObjectNode parent, String where, String key) {
        if (parent.get(key) == null) {
            throw new ConfigException(where + ": the key " + key + " is missing");
        }
        return text(parent.get(key), where + "." + key);
    }

    static String optional(ObjectNode parent, String where, String key) {
        JsonNode value = parent.get(key);
        return value == null ? null : text(value, where + "." + key);
    }

    static String text(JsonNode value, String where) {
        if (!value.isTextual()) {
            throw new ConfigException(where + " must be a string");
        }
        return value.asText();
    }

    /** An integer of 1 or more under the key, or the default when the key is absent. */
    static long positiveIntOr(ObjectNode parent, String where, String key, long defaultValue) {
        JsonNode value = parent.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 1) {
            throw new ConfigException(where + "." + key + " must be an integer of 1 or more");
        }
        return value.asInt();
    }
}
