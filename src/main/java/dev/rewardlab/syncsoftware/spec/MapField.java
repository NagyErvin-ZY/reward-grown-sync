package dev.rewardlab.syncsoftware.spec;

import dev.rewardlab.syncsoftware.json.PathExpr;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * One field of the {@code map} step: a path into the old body, or a literal value.
 *
 * @param field the name of the field in the new body
 * @param path the path, or null when the value is a literal
 * @param literal the literal value; used only when the path is null
 */
public record MapField(String field, PathExpr path, JsonNode literal) {
}
