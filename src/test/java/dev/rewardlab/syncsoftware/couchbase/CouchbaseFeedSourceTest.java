package dev.rewardlab.syncsoftware.couchbase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.json.Json;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CouchbaseFeedSourceTest {

    private final CouchbaseSession session = mock(CouchbaseSession.class);
    private final CouchbaseDocuments documents = mock(CouchbaseDocuments.class);

    private CouchbaseFeedSource source() {
        when(session.documents()).thenReturn(documents);
        return new CouchbaseFeedSource(session, "r", "feed");
    }

    private static Found document(String text) throws IOException {
        return new Found(text, Json.parse(text), 1L, Optional.empty());
    }

    private static String entry(String id) {
        return "{\"id\":\"" + id + "\",\"key\":\"k\",\"body\":{\"type\":\"order\"}}";
    }

    @Test
    void pollReadsTheEntriesAfterTheSavedPosition() throws IOException {
        when(documents.get(CouchbaseKeys.routeCursor("r"))).thenReturn(document("{\"n\":1}"));
        when(documents.get(CouchbaseKeys.feedEntry("feed", 2))).thenReturn(document(entry("a2")));
        when(documents.get(CouchbaseKeys.feedEntry("feed", 3))).thenReturn(document(entry("a3")));

        List<Incoming> items = source().poll();

        assertThat(items).extracting(Incoming::id).containsExactly("a2", "a3");
        assertThat(items).extracting(Incoming::position).containsExactly(2L, 3L);
    }

    @Test
    void pollStartsAtTheFirstEntryWhenNothingIsSaved() throws IOException {
        when(documents.get(CouchbaseKeys.feedEntry("feed", 1))).thenReturn(document(entry("a1")));

        List<Incoming> items = source().poll();

        assertThat(items).extracting(Incoming::position).containsExactly(1L);
    }

    @Test
    void theSavedPositionIsReadOnceEvenWhenItIsZero() throws IOException {
        when(documents.get(CouchbaseKeys.feedEntry("feed", 1))).thenReturn(document(entry("a1")));
        CouchbaseFeedSource source = source();

        source.poll();
        List<Incoming> again = source.poll();

        assertThat(again).extracting(Incoming::position).containsExactly(1L);
        verify(documents, times(1)).get(CouchbaseKeys.routeCursor("r"));
    }

    @Test
    void pollReturnsNothingWhenTheNextEntryIsMissing() throws IOException {
        when(documents.get(CouchbaseKeys.feedEntry("feed", 1))).thenReturn(null);

        assertThat(source().poll()).isEmpty();
    }

    @Test
    void pollReturnsAtMostOneHundredEntries() throws IOException {
        for (int number = 1; number <= 150; number++) {
            when(documents.get(CouchbaseKeys.feedEntry("feed", number))).thenReturn(document(entry("a" + number)));
        }

        assertThat(source().poll()).hasSize(100);
    }

    @Test
    void anEntryThatIsNotJsonIsReturnedAsAnUnusableItem() {
        Found notJson = new Found("not json",
                com.fasterxml.jackson.databind.node.MissingNode.getInstance(), 1L, Optional.empty());
        when(documents.get(CouchbaseKeys.feedEntry("feed", 1))).thenReturn(notJson);

        List<Incoming> items = source().poll();

        assertThat(items).hasSize(1);
        assertThat(items.get(0).usable()).isFalse();
        assertThat(items.get(0).payload()).isEqualTo("not json");
    }

    @Test
    void pollWithoutANewEntryReadsFromTheCommittedPositionAgain() throws IOException {
        when(documents.get(CouchbaseKeys.feedEntry("feed", 1))).thenReturn(document(entry("a1")));
        CouchbaseFeedSource source = source();

        source.poll();
        List<Incoming> again = source.poll();

        assertThat(again).extracting(Incoming::position).containsExactly(1L);
    }

    @Test
    void commitStoresThePositionAndLaterPollsStartAfterIt() throws IOException {
        when(documents.get(CouchbaseKeys.feedEntry("feed", 3))).thenReturn(document(entry("a3")));
        CouchbaseFeedSource source = source();
        Incoming first = new Incoming("a2", "k", "{}", "feed", 2, true);

        source.commit(first);
        List<Incoming> items = source.poll();

        verify(documents).upsert(eq(CouchbaseKeys.routeCursor("r")), any());
        verify(documents, never()).get(CouchbaseKeys.routeCursor("r"));
        assertThat(items).extracting(Incoming::position).containsExactly(3L);
    }

    @Test
    void aFailedPollDropsTheSessionAndFailsTheCall() {
        when(documents.get(any())).thenThrow(new IllegalStateException("down"));
        CouchbaseFeedSource source = source();

        assertThatThrownBy(source::poll).isInstanceOf(IllegalStateException.class);
        verify(session).reset();
    }

    @Test
    void aFailedCommitDropsTheSessionAndFailsTheCall() {
        when(documents.get(any())).thenReturn(null);
        CouchbaseFeedSource source = source();
        org.mockito.Mockito.doThrow(new IllegalStateException("down")).when(documents).upsert(any(), any());

        assertThatThrownBy(() -> source.commit(new Incoming("a1", "k", "{}", "feed", 1, true)))
                .isInstanceOf(IllegalStateException.class);
        verify(session).reset();
    }

    @Test
    void closeDropsTheSession() {
        source().close();

        verify(session).reset();
    }
}
