package dev.rewardlab.syncsoftware.pipeline;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.json.Json;

/** Builds the event that goes to the DLQ (SPEC section 8). */
public final class DeadLetter {

    private DeadLetter() {
    }

    /**
     * @param route the route name
     * @param incoming the item that failed
     * @param error the error name: parse, key, value or sink
     * @param key the key of the event at the time of the error
     */
    public static Event of(String route, Incoming incoming, String error, String key) {
        String payload = incoming.payload() == null ? "" : incoming.payload();
        ObjectNode body = Json.newObject();
        body.put("error", error);
        body.put("route", route);
        body.put("id", incoming.id());
        body.put("payload", payload);
        return new Event("dlq:" + route + ":" + incoming.id(), key, body, incoming.lane(), incoming.position(), 0);
    }
}
