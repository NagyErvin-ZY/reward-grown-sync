package dev.rewardlab.syncsoftware.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.json.Json;
import dev.rewardlab.syncsoftware.json.PathExpr;
import dev.rewardlab.syncsoftware.spec.MapField;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import java.io.IOException;
import java.util.Map;

/** The steps of SPEC section 4 between the read and the write: parse, where, key, map and sum. */
public final class Transform {

    private final RouteSpec spec;

    public Transform(RouteSpec spec) {
        this.spec = spec;
    }

    /** Runs the steps for one item. The result is an event, a filter, or a failure with its DLQ error name. */
    public Step apply(Incoming incoming) {
        ObjectNode body;
        try {
            body = bodyOf(incoming);
        } catch (IOException | IllegalArgumentException notAnObject) {
            return Step.failed("parse", incoming.key());
        }
        return afterParse(incoming, body);
    }

    private static ObjectNode bodyOf(Incoming incoming) throws IOException {
        if (!incoming.usable()) {
            throw new IllegalArgumentException("the source found no usable event");
        }
        return Json.parseObject(incoming.payload());
    }

    private Step afterParse(Incoming incoming, ObjectNode body) {
        if (!matches(body)) {
            return Step.filtered();
        }
        String key = keyOf(body, incoming.key());
        if (key == null) {
            return Step.failed("key", incoming.key());
        }
        ObjectNode newBody = spec.map() == null ? body : project(body);
        return eventStep(incoming, key, newBody);
    }

    private boolean matches(ObjectNode body) {
        for (Map.Entry<PathExpr, JsonNode> condition : spec.where().entrySet()) {
            JsonNode value = condition.getKey().find(body);
            if (value == null || !Json.equal(value, condition.getValue())) {
                return false;
            }
        }
        return true;
    }

    /** The new key, or null when the path does not hold a string or an integer. */
    private String keyOf(ObjectNode body, String sourceKey) {
        if (spec.key() == null) {
            return sourceKey;
        }
        JsonNode value = spec.key().find(body);
        if (value == null || !(value.isTextual() || value.isIntegralNumber())) {
            return null;
        }
        return value.asText();
    }

    private ObjectNode project(ObjectNode body) {
        ObjectNode projected = Json.newObject();
        for (MapField field : spec.map()) {
            JsonNode value = field.path() == null ? field.literal() : field.path().find(body);
            if (value != null) {
                projected.set(field.field(), value);
            }
        }
        return projected;
    }

    private Step eventStep(Incoming incoming, String key, ObjectNode body) {
        PathExpr sumPath = spec.to().sum();
        if (sumPath == null) {
            return Step.ready(new Event(incoming.id(), key, body, incoming.lane(), incoming.position(), 0));
        }
        JsonNode sum = sumPath.find(body);
        if (sum == null || !Json.isLongInteger(sum)) {
            return Step.failed("value", key);
        }
        return Step.ready(new Event(incoming.id(), key, body, incoming.lane(), incoming.position(), sum.asLong()));
    }
}
