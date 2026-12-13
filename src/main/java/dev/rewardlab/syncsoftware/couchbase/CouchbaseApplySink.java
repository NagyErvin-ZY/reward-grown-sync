package dev.rewardlab.syncsoftware.couchbase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.json.Json;
import dev.rewardlab.syncsoftware.json.Sums;

/**
 * Keeps one state document for each key: {@code last}, {@code count} and {@code sum}. The field {@code _sync}
 * records the last position that each route and lane applied. A replace is a compare-and-swap, and it keeps
 * the other fields and the expiry of the document.
 */
public final class CouchbaseApplySink implements Sink {

    private static final String SYNC_FIELD = "_sync";

    private final CouchbaseSession session;
    private final String route;
    private final String prefix;

    public CouchbaseApplySink(Connections.Couchbase settings, String route, String prefix) {
        this(new CouchbaseSession(settings), route, prefix);
    }

    CouchbaseApplySink(CouchbaseSession session, String route, String prefix) {
        this.session = session;
        this.route = route;
        this.prefix = prefix;
    }

    @Override
    public Outcome write(Event event) throws SinkFailure {
        try {
            return applyUntilSettled(event);
        } catch (RuntimeException failure) {
            session.reset();
            throw CouchbaseFailures.translate(failure);
        }
    }

    @Override
    public void close() {
        session.reset();
    }

    private Outcome applyUntilSettled(Event event) {
        CouchbaseDocuments documents = session.documents();
        String documentId = CouchbaseKeys.applyDocument(prefix, event.key());
        return CouchbaseDocuments.untilSettled(() -> step(documents, documentId, event));
    }

    /** One compare-and-swap attempt. Returns null when another writer changed the document. */
    private Outcome step(CouchbaseDocuments documents, String documentId, Event event) {
        Found current = documents.get(documentId);
        if (current == null) {
            ObjectNode created = Json.newObject();
            applyTo(created, event, 0);
            return documents.insert(documentId, created) ? Outcome.STORED : null;
        }
        ObjectNode state = objectOf(current.json());
        if (seenPosition(state, event) >= event.position()) {
            return Outcome.PRESENT;
        }
        long sum = state.path("sum").asLong(0);
        if (!Sums.fits(sum, event.delta())) {
            return Outcome.VALUE_REJECTED;
        }
        applyTo(state, event, sum);
        return documents.replace(documentId, state, current) ? Outcome.STORED : null;
    }

    private void applyTo(ObjectNode state, Event event, long sum) {
        state.set("last", event.body());
        state.put("count", state.path("count").asLong(0) + 1);
        state.put("sum", sum + event.delta());
        childObject(childObject(state, SYNC_FIELD), route).put(event.lane(), event.position());
    }

    private long seenPosition(ObjectNode state, Event event) {
        return state.path(SYNC_FIELD).path(route).path(event.lane()).asLong(-1);
    }

    private static ObjectNode objectOf(JsonNode document) {
        if (!document.isObject()) {
            throw new IllegalStateException("the state document is not a JSON object");
        }
        return (ObjectNode) document;
    }

    /** The object under the name, created when it is missing or is not an object. */
    private static ObjectNode childObject(ObjectNode parent, String name) {
        JsonNode existing = parent.get(name);
        return existing != null && existing.isObject() ? (ObjectNode) existing : parent.putObject(name);
    }
}
