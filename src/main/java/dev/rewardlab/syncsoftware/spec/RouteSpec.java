package dev.rewardlab.syncsoftware.spec;

import dev.rewardlab.syncsoftware.json.PathExpr;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;

/**
 * One route of the YAML file (SPEC section 3).
 *
 * @param name the route name
 * @param from the source
 * @param to the sink
 * @param dlq the dead-letter sink, or null when there is none
 * @param where the conditions: each path must hold a value equal to the given value; never null
 * @param key the path of the new key, or null to keep the key of the source
 * @param map the fields of the new body, or null to keep the body
 * @param retry the retry values
 */
public record RouteSpec(String name, SourceSpec from, SinkSpec to, SinkSpec dlq, Map<PathExpr, JsonNode> where,
                        PathExpr key, List<MapField> map, RetryPolicy retry) {
}
