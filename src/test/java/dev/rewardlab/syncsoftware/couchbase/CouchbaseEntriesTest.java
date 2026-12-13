package dev.rewardlab.syncsoftware.couchbase;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.node.MissingNode;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.json.Json;
import java.io.IOException;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CouchbaseEntriesTest {

    private static Found document(String text) throws IOException {
        return new Found(text, Json.parse(text), 1L, Optional.empty());
    }

    @Test
    void aTextThatIsNotJsonIsUnusableWithItsTextAsPayload() {
        Found notJson = new Found("not json", MissingNode.getInstance(), 1L, Optional.empty());

        Incoming item = CouchbaseEntries.toIncoming("feed", 4, notJson);

        assertThat(item.usable()).isFalse();
        assertThat(item.id()).isEqualTo("feed:4");
        assertThat(item.key()).isEmpty();
        assertThat(item.payload()).isEqualTo("not json");
        assertThat(item.lane()).isEqualTo("feed");
        assertThat(item.position()).isEqualTo(4);
    }

    @Test
    void aValidEntryKeepsItsIdKeyAndBodyText() throws IOException {
        Incoming item = CouchbaseEntries.toIncoming("feed", 1,
                document("{\"id\":\"a1\",\"key\":\"k1\",\"body\":{\"type\":\"order\"}}"));

        assertThat(item.usable()).isTrue();
        assertThat(item.id()).isEqualTo("a1");
        assertThat(item.key()).isEqualTo("k1");
        assertThat(item.payload()).isEqualTo("{\"type\":\"order\"}");
    }

    @Test
    void anEntryWithAnEmptyIdIsUnusableWithTheJsonTextOfItsBody() throws IOException {
        Incoming item = CouchbaseEntries.toIncoming("feed", 2,
                document("{\"id\":\"\",\"key\":\"k\",\"body\":{\"type\":\"order\"}}"));

        assertThat(item.usable()).isFalse();
        assertThat(item.id()).isEqualTo("feed:2");
        assertThat(item.key()).isEmpty();
        assertThat(item.payload()).isEqualTo("{\"type\":\"order\"}");
    }

    @Test
    void anEntryWithANonTextIdIsUnusable() throws IOException {
        assertThat(CouchbaseEntries.toIncoming("feed", 3,
                document("{\"id\":7,\"key\":\"k\",\"body\":{}}")).usable()).isFalse();
    }

    @Test
    void anEntryWithANonTextKeyIsUnusable() throws IOException {
        assertThat(CouchbaseEntries.toIncoming("feed", 3,
                document("{\"id\":\"a1\",\"key\":5,\"body\":{}}")).usable()).isFalse();
    }

    @Test
    void anEntryWithoutAKeyIsUnusable() throws IOException {
        assertThat(CouchbaseEntries.toIncoming("feed", 3,
                document("{\"id\":\"a1\",\"body\":{}}")).usable()).isFalse();
    }

    @Test
    void anEntryWhoseBodyIsNotAnObjectIsUnusableWithTheJsonTextOfTheBody() throws IOException {
        Incoming item = CouchbaseEntries.toIncoming("feed", 3,
                document("{\"id\":\"a1\",\"key\":\"k\",\"body\":\"text\"}"));

        assertThat(item.usable()).isFalse();
        assertThat(item.payload()).isEqualTo("\"text\"");
    }

    @Test
    void aDocumentWithoutABodyIsUnusableWithItsWholeTextAsPayload() throws IOException {
        Incoming item = CouchbaseEntries.toIncoming("feed", 3, document("{\"id\":\"a1\"}"));

        assertThat(item.usable()).isFalse();
        assertThat(item.payload()).isEqualTo("{\"id\":\"a1\"}");
    }

    @Test
    void aJsonValueThatIsNotAnObjectIsUnusable() throws IOException {
        Incoming item = CouchbaseEntries.toIncoming("feed", 5, document("[1,2]"));

        assertThat(item.usable()).isFalse();
        assertThat(item.id()).isEqualTo("feed:5");
        assertThat(item.payload()).isEqualTo("[1,2]");
    }

    @Test
    void anEmptyStringKeyIsAllowed() throws IOException {
        Incoming item = CouchbaseEntries.toIncoming("feed", 1,
                document("{\"id\":\"a1\",\"key\":\"\",\"body\":{}}"));

        assertThat(item.usable()).isTrue();
        assertThat(item.key()).isEmpty();
    }
}
