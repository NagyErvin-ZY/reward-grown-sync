package dev.rewardlab.syncsoftware.couchbase;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Incoming;

/** Turns a feed entry into an item of the source (SPEC sections 5 and 8). */
final class CouchbaseEntries {

    private CouchbaseEntries() {
    }

    /**
     * An entry that is not JSON, or not an entry, is unusable. Its payload is its text, or the JSON text of its body.
     * An unusable entry has the id {@code <feed>:<number>}.
     */
    static Incoming toIncoming(String feed, long number, Found entry) {
        JsonNode document = entry.json();
        if (document.isMissingNode()) {
            return new Incoming(feed + ":" + number, "", entry.text(), CouchbaseFeedSource.LANE, number, false);
        }
        boolean usable = isEntry(document);
        String id = usable ? document.get("id").asText() : feed + ":" + number;
        String key = usable ? document.get("key").asText() : "";
        String payload = document.has("body") ? document.get("body").toString() : document.toString();
        return new Incoming(id, key, payload, CouchbaseFeedSource.LANE, number, usable);
    }

    /** An entry is {@code {"id": non-empty string, "key": string, "body": object}}. */
    static boolean isEntry(JsonNode document) {
        return document.isObject() && isNonEmptyText(document.path("id"))
                && document.path("key").isTextual() && document.path("body").isObject();
    }

    private static boolean isNonEmptyText(JsonNode value) {
        return value.isTextual() && !value.asText().isEmpty();
    }
}
