package dev.rewardlab.syncsoftware.couchbase;

import com.couchbase.client.core.error.CasMismatchException;
import com.couchbase.client.core.error.DocumentExistsException;
import com.couchbase.client.core.error.DocumentNotFoundException;
import com.couchbase.client.java.Collection;
import com.couchbase.client.java.codec.RawJsonTranscoder;
import com.couchbase.client.java.kv.GetOptions;
import com.couchbase.client.java.kv.GetResult;
import com.couchbase.client.java.kv.InsertOptions;
import com.couchbase.client.java.kv.ReplaceOptions;
import com.couchbase.client.java.kv.UpsertOptions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.json.Json;
import java.io.IOException;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The documents of one collection, as JSON. A replace keeps the expiry time of the document and
 * fails when another writer changed the document (compare and swap).
 */
public final class CouchbaseDocuments {

    private static final RawJsonTranscoder JSON = RawJsonTranscoder.INSTANCE;

    /**
     * A document with its text, its JSON value, its compare-and-swap value and its expiry time. The JSON value is
     * a missing node when the text is not JSON.
     */
    public record Found(String text, JsonNode json, long cas, Optional<Instant> expiry) {
    }

    private final Collection collection;

    CouchbaseDocuments(Collection collection) {
        this.collection = collection;
    }

    /** The document, or null when there is none. */
    public Found get(String id) {
        boolean missing = false;
        GetResult result = null;
        try {
            result = collection.get(id, GetOptions.getOptions().withExpiry(true).transcoder(JSON));
        } catch (DocumentNotFoundException absent) {
            missing = true;
        }
        if (missing) {
            return null;
        }
        String text = result.contentAs(String.class);
        return new Found(text, parse(text), result.cas(), result.expiryTime());
    }

    /** Creates the document. Returns false when the id is taken. */
    public boolean insert(String id, JsonNode content) {
        boolean taken = false;
        try {
            collection.insert(id, content.toString(), InsertOptions.insertOptions().transcoder(JSON));
        } catch (DocumentExistsException existing) {
            taken = true;
        }
        if (taken) {
            return false;
        }
        return true;
    }

    /** Replaces the document that was read as current. Returns false when it changed since. */
    public boolean replace(String id, JsonNode content, Found current) {
        boolean stale = false;
        try {
            collection.replace(id, content.toString(), replaceOptions(current));
        } catch (CasMismatchException | DocumentNotFoundException changed) {
            stale = true;
        }
        if (stale) {
            return false;
        }
        return true;
    }

    public void upsert(String id, JsonNode content) {
        collection.upsert(id, content.toString(), UpsertOptions.upsertOptions().transcoder(JSON));
    }

    /**
     * Runs a compare-and-swap step again until it settles. A step returns null when another writer changed
     * a document in the meantime, and then the step starts over.
     */
    public static Outcome untilSettled(Supplier<Outcome> step) {
        Outcome outcome = null;
        while (outcome == null) {
            outcome = step.get();
        }
        return outcome;
    }

    /** A document with one number field {@code n}. */
    public static ObjectNode numbered(long number) {
        ObjectNode document = Json.newObject();
        document.put("n", number);
        return document;
    }

    private static ReplaceOptions replaceOptions(Found current) {
        ReplaceOptions options = ReplaceOptions.replaceOptions().cas(current.cas()).transcoder(JSON);
        return current.expiry().map(instant -> options.expiry(instant)).orElse(options);
    }

    private static JsonNode parse(String text) {
        try {
            return Json.parse(text);
        } catch (IOException notJson) {
            return MissingNode.getInstance();
        }
    }
}
