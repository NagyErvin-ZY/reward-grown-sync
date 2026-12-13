package dev.rewardlab.syncsoftware.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.spec.MapField;
import dev.rewardlab.syncsoftware.json.PathExpr;
import dev.rewardlab.syncsoftware.spec.RetryPolicy;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads the {@code routes} list (SPEC section 3). */
final class RouteParser {

    private static final Set<String> ROUTE_KEYS = Set.of("name", "from", "to", "where", "key", "map", "dlq", "retry");

    private RouteParser() {
    }

    static List<RouteSpec> parseAll(JsonNode node) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw new ConfigException("routes must be a list with one route or more");
        }
        List<RouteSpec> routes = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int index = 0; index < node.size(); index++) {
            RouteSpec route = parse(node.get(index), "routes[" + index + "]");
            if (!names.add(route.name())) {
                throw new ConfigException("the route name " + route.name() + " occurs twice");
            }
            routes.add(route);
        }
        return routes;
    }

    static RouteSpec parse(JsonNode node, String where) {
        ObjectNode object = Fields.object(node, where);
        Fields.onlyKeys(object, where, ROUTE_KEYS);
        String name = Names.checked(Fields.required(object, where, "name"), Names.ROUTE, where + ".name");
        SourceSpec from = EndpointParser.source(Fields.requiredObject(object, where, "from"), where + ".from");
        SinkSpec to = EndpointParser.sink(Fields.requiredObject(object, where, "to"), where + ".to");
        SinkSpec dlq = dlq(object, where);
        requireDifferentPlaces(name, from, to, dlq);
        Map<PathExpr, JsonNode> conditions = StepParser.conditions(object.get("where"), where + ".where");
        PathExpr key = StepParser.key(Fields.optional(object, where, "key"), where + ".key");
        List<MapField> map = object.has("map") ? StepParser.map(object.get("map"), where + ".map") : null;
        RetryPolicy retry = retry(Fields.optionalObject(object, where, "retry"), where + ".retry");
        return new RouteSpec(name, from, to, dlq, conditions, key, map, retry);
    }

    /** Reads the {@code retry} key (SPEC section 3, error 10). */
    private static RetryPolicy retry(ObjectNode node, String where) {
        if (node == null) {
            return RetryPolicy.DEFAULT;
        }
        Fields.onlyKeys(node, where, Set.of("backoff_ms", "max_backoff_ms", "max_attempts"));
        long backoff = Fields.positiveIntOr(node, where, "backoff_ms", RetryPolicy.DEFAULT.backoffMs());
        long maximum = Fields.positiveIntOr(node, where, "max_backoff_ms", RetryPolicy.DEFAULT.maxBackoffMs());
        long attempts = Fields.positiveIntOr(node, where, "max_attempts", RetryPolicy.DEFAULT.maxAttempts());
        if (maximum < backoff) {
            throw new ConfigException(where + ": max_backoff_ms is less than backoff_ms");
        }
        return new RetryPolicy(backoff, maximum, (int) attempts);
    }

    private static SinkSpec dlq(ObjectNode object, String where) {
        ObjectNode node = Fields.optionalObject(object, where, "dlq");
        if (node == null) {
            return null;
        }
        SinkSpec dlq = EndpointParser.sink(node, where + ".dlq");
        if (dlq.apply()) {
            throw new ConfigException(where + ".dlq must be an append sink");
        }
        return dlq;
    }

    private static void requireDifferentPlaces(String name, SourceSpec from, SinkSpec to, SinkSpec dlq) {
        if (ConfigParser.sameTarget(from, to) || (dlq != null && ConfigParser.sameTarget(from, dlq))) {
            throw new ConfigException("route " + name + ": a sink or the DLQ is the same place as the source");
        }
    }
}
