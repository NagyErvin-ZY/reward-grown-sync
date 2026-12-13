package dev.rewardlab.syncsoftware.couchbase;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.json.Json;

/**
 * Appends entries to a feed. A marker document per event id records the number of the entry. The entry is
 * inserted only when its number is free, so the feed has no gaps and each id has one entry.
 */
public final class CouchbaseFeedSink implements Sink {

    private final CouchbaseSession session;
    private final String feed;

    public CouchbaseFeedSink(Connections.Couchbase settings, String feed) {
        this(new CouchbaseSession(settings), feed);
    }

    CouchbaseFeedSink(CouchbaseSession session, String feed) {
        this.session = session;
        this.feed = feed;
    }

    @Override
    public Outcome write(Event event) throws SinkFailure {
        try {
            return appendUntilSettled(event);
        } catch (RuntimeException failure) {
            session.reset();
            throw CouchbaseFailures.translate(failure);
        }
    }

    @Override
    public void close() {
        session.reset();
    }

    private Outcome appendUntilSettled(Event event) {
        CouchbaseDocuments documents = session.documents();
        String markerId = CouchbaseKeys.feedMarker(feed, event.id());
        return CouchbaseDocuments.untilSettled(() -> step(documents, markerId, event));
    }

    /** One step of the protocol. Returns null when another writer changed a document, and the caller tries again. */
    private Outcome step(CouchbaseDocuments documents, String markerId, Event event) {
        Found claim = documents.get(markerId);
        if (claim == null) {
            documents.insert(markerId, claimOf(event.id(), nextNumber(documents)));
            return null;
        }
        long number = claim.json().path("n").asLong();
        String entryId = CouchbaseKeys.feedEntry(feed, number);
        Found entry = documents.get(entryId);
        if (entry == null) {
            return documents.insert(entryId, entryOf(event)) ? recordNumber(documents, number) : null;
        }
        if (event.id().equals(entry.json().path("id").asText())) {
            return Outcome.PRESENT;
        }
        documents.replace(markerId, claimOf(event.id(), number + 1), claim);
        return null;
    }

    private long nextNumber(CouchbaseDocuments documents) {
        Found hint = documents.get(CouchbaseKeys.feedHint(feed));
        return hint == null ? 1 : hint.json().path("n").asLong() + 1;
    }

    private Outcome recordNumber(CouchbaseDocuments documents, long number) {
        documents.upsert(CouchbaseKeys.feedHint(feed), CouchbaseDocuments.numbered(number));
        return Outcome.STORED;
    }

    private static ObjectNode claimOf(String eventId, long number) {
        ObjectNode claim = Json.newObject();
        claim.put("id", eventId);
        claim.put("n", number);
        return claim;
    }

    private static ObjectNode entryOf(Event event) {
        ObjectNode entry = Json.newObject();
        entry.put("id", event.id());
        entry.put("key", event.key());
        entry.set("body", event.body());
        return entry;
    }
}
