package dev.rewardlab.syncsoftware.it.couchbase;

import com.couchbase.client.core.error.DocumentExistsException;
import com.couchbase.client.core.error.DocumentNotFoundException;
import com.couchbase.client.java.Bucket;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.Collection;
import com.couchbase.client.java.codec.RawBinaryTranscoder;
import com.couchbase.client.java.codec.RawJsonTranscoder;
import com.couchbase.client.java.kv.GetOptions;
import com.couchbase.client.java.kv.InsertOptions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.it.model.Row;
import dev.rewardlab.syncsoftware.json.Json;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads and writes the documents of the real Couchbase server, in the way that SPEC section 5 describes the writers.
 * One connection serves all tests of the JVM.
 */
public final class CouchbaseTestClient {

    static final String CONNECTION = "couchbase://127.0.0.1";
    private static final RawJsonTranscoder JSON = RawJsonTranscoder.INSTANCE;
    private static CouchbaseTestClient shared;

    private final Collection collection;

    private CouchbaseTestClient() {
        Cluster cluster = Cluster.connect(CONNECTION, "Administrator", "password");
        Bucket bucket = cluster.bucket("sync");
        bucket.waitUntilReady(Duration.ofSeconds(10));
        this.collection = bucket.defaultCollection();
    }

    public static synchronized CouchbaseTestClient shared() {
        if (shared == null) {
            shared = new CouchbaseTestClient();
        }
        return shared;
    }

    /** Appends an entry at the first number that is not used, and returns that number. */
    public long appendEntry(String feed, Row row) throws Exception {
        ObjectNode entry = Json.newObject();
        entry.put("id", row.id());
        entry.put("key", row.key());
        entry.set("body", Json.parse(row.body()));
        for (long number = 1; ; number++) {
            if (insert(feed + "::" + number, entry)) {
                return number;
            }
        }
    }

    /** Appends a document with the given JSON text at the first number that is not used, and returns that number. */
    public long appendText(String feed, String text) throws Exception {
        for (long number = 1; ; number++) {
            if (insertText(feed + "::" + number, text)) {
                return number;
            }
        }
    }

    /** Appends the bytes of the text as a binary document, which is not JSON. Returns the number of the entry. */
    public long appendBinary(String feed, String text) {
        for (long number = 1; ; number++) {
            try {
                collection.insert(feed + "::" + number, text.getBytes(StandardCharsets.UTF_8),
                        InsertOptions.insertOptions().transcoder(RawBinaryTranscoder.INSTANCE));
                return number;
            } catch (DocumentExistsException taken) {
                // The number is used: the next number is tried.
            }
        }
    }

    /** Reads the entries of a feed by number, until the first missing number. */
    public List<Row> readFeed(String feed) throws Exception {
        List<Row> rows = new ArrayList<>();
        for (long number = 1; ; number++) {
            JsonNode entry = get(feed + "::" + number);
            if (entry == null) {
                return rows;
            }
            rows.add(new Row(entry.get("id").asText(), entry.get("key").asText(), entry.get("body").toString()));
        }
    }

    /** Removes the entries of a feed by number, until the first missing number. */
    public void removeFeed(String feed) {
        long number = 1;
        while (remove(feed + "::" + number)) {
            number++;
        }
    }

    /** The document of a key of an apply sink, or null when it does not exist. */
    public JsonNode state(String prefix, String key) throws Exception {
        return get(prefix + "::" + key);
    }

    /** Removes a document. Returns false when it does not exist. */
    public boolean remove(String id) {
        try {
            collection.remove(id);
            return true;
        } catch (DocumentNotFoundException absent) {
            return false;
        }
    }

    private boolean insert(String id, JsonNode content) {
        return insertText(id, content.toString());
    }

    private boolean insertText(String id, String text) {
        try {
            collection.insert(id, text, InsertOptions.insertOptions().transcoder(JSON));
            return true;
        } catch (DocumentExistsException taken) {
            return false;
        }
    }

    private JsonNode get(String id) throws Exception {
        try {
            String text = collection.get(id, GetOptions.getOptions().transcoder(JSON)).contentAs(String.class);
            return Json.parse(text);
        } catch (DocumentNotFoundException absent) {
            return null;
        }
    }
}
