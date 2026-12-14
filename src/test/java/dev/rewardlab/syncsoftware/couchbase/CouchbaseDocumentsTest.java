package dev.rewardlab.syncsoftware.couchbase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.couchbase.client.core.error.CasMismatchException;
import com.couchbase.client.core.error.DocumentExistsException;
import com.couchbase.client.core.error.DocumentNotFoundException;
import com.couchbase.client.core.error.context.ErrorContext;
import com.couchbase.client.java.Collection;
import com.couchbase.client.java.codec.RawJsonTranscoder;
import com.couchbase.client.java.kv.GetOptions;
import com.couchbase.client.java.kv.GetResult;
import com.couchbase.client.java.kv.InsertOptions;
import com.couchbase.client.java.kv.ReplaceOptions;
import com.couchbase.client.java.kv.UpsertOptions;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Outcome;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CouchbaseDocumentsTest {

    private static final Instant EXPIRY = Instant.parse("2030-01-01T00:00:00Z");

    private final Collection collection = mock(Collection.class);
    private final CouchbaseDocuments documents = new CouchbaseDocuments(collection);

    /** A stored value, as the Couchbase client returns it: the raw bytes of the text, with a cas and an expiry. */
    private static GetResult stored(String text, long cas, Optional<Instant> expiry) {
        return new GetResult(text.getBytes(StandardCharsets.UTF_8), 0, cas, expiry, RawJsonTranscoder.INSTANCE);
    }

    /** A document that was read as {"n":1}, with the given cas and expiry time. */
    private static Found readAsOne(long cas, Optional<Instant> expiry) {
        return new Found("{\"n\":1}", CouchbaseDocuments.numbered(1), cas, expiry);
    }

    private ReplaceOptions replaceOptionsSent() {
        ArgumentCaptor<ReplaceOptions> options = ArgumentCaptor.forClass(ReplaceOptions.class);
        verify(collection).replace(eq("k1"), eq("{\"n\":2}"), options.capture());
        return options.getValue();
    }

    @Test
    void aDocumentThatDoesNotExistIsNull() {
        when(collection.get(eq("k1"), any(GetOptions.class)))
                .thenThrow(new DocumentNotFoundException(mock(ErrorContext.class)));

        assertThat(documents.get("k1")).isNull();
    }

    @Test
    void aStoredDocumentKeepsItsTextItsJsonItsCasAndItsExpiryTime() {
        when(collection.get(eq("k1"), any(GetOptions.class))).thenReturn(stored("{\"n\":3}", 42L, Optional.of(EXPIRY)));

        Found found = documents.get("k1");

        assertThat(found.text()).isEqualTo("{\"n\":3}");
        assertThat(found.json().path("n").asLong()).isEqualTo(3);
        assertThat(found.cas()).isEqualTo(42L);
        assertThat(found.expiry()).contains(EXPIRY);
    }

    @Test
    void aStoredDocumentWithoutAnExpiryTimeHasAnEmptyExpiryTime() {
        when(collection.get(eq("k1"), any(GetOptions.class))).thenReturn(stored("{\"n\":3}", 42L, Optional.empty()));

        assertThat(documents.get("k1").expiry()).isEmpty();
    }

    @Test
    void aStoredTextThatIsNotJsonHasAMissingJsonValue() {
        when(collection.get(eq("k1"), any(GetOptions.class))).thenReturn(stored("not json", 1L, Optional.empty()));

        Found found = documents.get("k1");

        assertThat(found.text()).isEqualTo("not json");
        assertThat(found.json().isMissingNode()).isTrue();
    }

    @Test
    void insertStoresTheJsonTextAndReportsSuccess() {
        assertThat(documents.insert("k1", CouchbaseDocuments.numbered(5))).isTrue();

        verify(collection).insert(eq("k1"), eq("{\"n\":5}"), any(InsertOptions.class));
    }

    @Test
    void insertOfATakenIdReportsFailure() {
        when(collection.insert(eq("k1"), any(), any(InsertOptions.class)))
                .thenThrow(new DocumentExistsException(mock(ErrorContext.class)));

        assertThat(documents.insert("k1", CouchbaseDocuments.numbered(5))).isFalse();
    }

    @Test
    void replaceStoresTheJsonTextGuardedByTheCasOfTheDocumentThatWasRead() {
        assertThat(documents.replace("k1", CouchbaseDocuments.numbered(2), readAsOne(42L, Optional.empty())))
                .isTrue();

        assertThat(replaceOptionsSent().build().cas()).isEqualTo(42L);
    }

    @Test
    void replaceKeepsTheExpiryTimeOfTheDocumentThatWasRead() {
        documents.replace("k1", CouchbaseDocuments.numbered(2), readAsOne(42L, Optional.of(EXPIRY)));

        assertThat(replaceOptionsSent().build().expiry().encode().absolute()).isEqualTo(EXPIRY);
    }

    @Test
    void replaceOfADocumentWithoutAnExpiryTimeSetsNoExpiry() {
        documents.replace("k1", CouchbaseDocuments.numbered(2), readAsOne(42L, Optional.empty()));

        assertThat(replaceOptionsSent().build().expiry().encode().isNone()).isTrue();
    }

    @Test
    void replaceOfADocumentThatChangedSinceTheReadReportsFailure() {
        when(collection.replace(eq("k1"), any(), any(ReplaceOptions.class)))
                .thenThrow(new CasMismatchException(mock(ErrorContext.class)));

        assertThat(documents.replace("k1", CouchbaseDocuments.numbered(2), readAsOne(42L, Optional.empty())))
                .isFalse();
    }

    @Test
    void replaceOfADocumentThatWasRemovedSinceTheReadReportsFailure() {
        when(collection.replace(eq("k1"), any(), any(ReplaceOptions.class)))
                .thenThrow(new DocumentNotFoundException(mock(ErrorContext.class)));

        assertThat(documents.replace("k1", CouchbaseDocuments.numbered(2), readAsOne(42L, Optional.empty())))
                .isFalse();
    }

    @Test
    void upsertStoresTheJsonTextWhateverWasThere() {
        documents.upsert("k1", CouchbaseDocuments.numbered(9));

        verify(collection).upsert(eq("k1"), eq("{\"n\":9}"), any(UpsertOptions.class));
    }

    @Test
    void aStepThatLosesARaceIsRunAgainUntilItSettles() {
        AtomicInteger calls = new AtomicInteger();

        Outcome outcome = CouchbaseDocuments.untilSettled(
                () -> calls.incrementAndGet() < 3 ? null : Outcome.STORED);

        assertThat(outcome).isEqualTo(Outcome.STORED);
        assertThat(calls).hasValue(3);
    }

    @Test
    void aNumberedDocumentHasTheNumberInFieldN() {
        assertThat(CouchbaseDocuments.numbered(7).toString()).isEqualTo("{\"n\":7}");
    }
}
