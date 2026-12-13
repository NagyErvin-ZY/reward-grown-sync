package dev.rewardlab.syncsoftware.it.couchbase;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rewardlab.syncsoftware.it.model.Canonical;
import dev.rewardlab.syncsoftware.it.model.Row;
import dev.rewardlab.syncsoftware.it.model.SinkFixture;
import dev.rewardlab.syncsoftware.it.model.SourceFixture;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** A Couchbase feed (source or append sink) or an apply prefix (apply sink) of a test route. */
public final class CouchbaseFixture implements SourceFixture, SinkFixture {

    private enum Form { SOURCE_FEED, APPEND_FEED, APPLY }

    private final Form form;
    private final String name;

    private CouchbaseFixture(Form form, String name) {
        this.form = form;
        this.name = name;
    }

    public static CouchbaseFixture sourceFeed(String feed) {
        return new CouchbaseFixture(Form.SOURCE_FEED, feed);
    }

    public static CouchbaseFixture appendFeed(String feed) {
        return new CouchbaseFixture(Form.APPEND_FEED, feed);
    }

    public static CouchbaseFixture apply(String prefix) {
        return new CouchbaseFixture(Form.APPLY, prefix);
    }

    @Override
    public String fromYaml() {
        return "{ couchbase: { feed: " + name + " } }";
    }

    @Override
    public String toYaml() {
        if (form == Form.APPLY) {
            return "{ couchbase: { prefix: " + name + ", mode: apply, sum: \"$.amount\" } }";
        }
        return "{ couchbase: { feed: " + name + ", mode: append } }";
    }

    /** Nothing to create: the documents are written by the writers. */
    @Override
    public void create() {
        // Couchbase has no object to create for a feed or a prefix.
    }

    @Override
    public void seed(List<Row> rows) throws Exception {
        CouchbaseTestClient client = CouchbaseTestClient.shared();
        for (Row row : rows) {
            client.appendEntry(name, row);
        }
    }

    @Override
    public List<String> read(List<Row> rows) throws Exception {
        CouchbaseTestClient client = CouchbaseTestClient.shared();
        List<String> lines = new ArrayList<>();
        if (form == Form.APPLY) {
            for (String key : keys(rows)) {
                JsonNode state = client.state(name, key);
                if (state != null) {
                    lines.add(Canonical.applyLine(key, state.get("count").asLong(), state.get("sum").asLong(),
                            Canonical.sorted(state.get("last"))));
                }
            }
            return lines;
        }
        for (Row row : client.readFeed(name)) {
            lines.add(Canonical.appendLine(row.id(), row.key(), row.body()));
        }
        return lines;
    }

    /** Removes the documents of the route: the feed entries, the private documents and the apply states. */
    @Override
    public void drop(String route, List<Row> rows) throws Exception {
        CouchbaseTestClient client = CouchbaseTestClient.shared();
        if (form == Form.APPLY) {
            for (String key : keys(rows)) {
                client.remove(name + "::" + key);
            }
        } else {
            client.removeFeed(name);
        }
        if (form == Form.SOURCE_FEED) {
            client.remove("sync::cursor::" + route);
        }
        if (form == Form.APPEND_FEED) {
            client.remove("sync::hint::" + name);
            for (Row row : rows) {
                client.remove("sync::mark::" + name + "::" + sha256(row.id()));
            }
        }
    }

    private static List<String> keys(List<Row> rows) {
        return rows.stream().map(Row::key).distinct().sorted().toList();
    }

    private static String sha256(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }
}
