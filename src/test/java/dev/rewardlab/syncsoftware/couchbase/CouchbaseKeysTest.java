package dev.rewardlab.syncsoftware.couchbase;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class CouchbaseKeysTest {

    @Test
    void theFeedEntryHasTheNumberAfterTwoColons() {
        assertThat(CouchbaseKeys.feedEntry("orders", 3)).isEqualTo("orders::3");
    }

    @Test
    void theMarkerHoldsTheSha256OfTheEventId() throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest("e1".getBytes(StandardCharsets.UTF_8));

        assertThat(CouchbaseKeys.feedMarker("orders", "e1"))
                .isEqualTo("sync::mark::orders::" + HexFormat.of().formatHex(digest));
        assertThat(CouchbaseKeys.feedMarker("orders", "e2")).isNotEqualTo(CouchbaseKeys.feedMarker("orders", "e1"));
    }

    @Test
    void thePrivateDocumentsUseTheSyncPrefix() {
        assertThat(CouchbaseKeys.feedHint("orders")).isEqualTo("sync::hint::orders");
        assertThat(CouchbaseKeys.routeCursor("route1")).isEqualTo("sync::cursor::route1");
    }

    @Test
    void anApplyDocumentIsThePrefixAndTheKey() {
        assertThat(CouchbaseKeys.applyDocument("state", "c1")).isEqualTo("state::c1");
    }
}
