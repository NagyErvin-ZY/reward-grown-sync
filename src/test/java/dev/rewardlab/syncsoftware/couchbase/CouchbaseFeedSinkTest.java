package dev.rewardlab.syncsoftware.couchbase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.couchbase.client.core.error.InvalidArgumentException;
import com.fasterxml.jackson.databind.JsonNode;
import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.json.Json;
import java.io.IOException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CouchbaseFeedSinkTest {

    private static final String FEED = "feed";

    private final CouchbaseSession session = mock(CouchbaseSession.class);
    private final CouchbaseDocuments documents = mock(CouchbaseDocuments.class);
    private final String marker = CouchbaseKeys.feedMarker(FEED, "a1");
    private final String hint = CouchbaseKeys.feedHint(FEED);

    private CouchbaseFeedSink sink() {
        when(session.documents()).thenReturn(documents);
        return new CouchbaseFeedSink(session, FEED);
    }

    private static Event event(String id) throws Exception {
        return new Event(id, "k", Json.parseObject("{\"type\":\"order\"}"), "p0", 1, 0);
    }

    private static Found document(String text) throws Exception {
        return new Found(text, Json.parse(text), 1L, Optional.empty());
    }

    private static Found claim(String id, long number) throws Exception {
        return document("{\"id\":\"" + id + "\",\"n\":" + number + "}");
    }

    private static Found entry(String id) throws Exception {
        return document("{\"id\":\"" + id + "\",\"key\":\"k\",\"body\":{}}");
    }

    @Test
    void aNewEventTakesTheNextNumberAndIsStored() throws Exception {
        when(documents.get(marker)).thenReturn(null, claim("a1", 1));
        when(documents.get(CouchbaseKeys.feedEntry(FEED, 1))).thenReturn(null);
        when(documents.insert(eq(marker), any())).thenReturn(true);
        when(documents.insert(eq(CouchbaseKeys.feedEntry(FEED, 1)), any())).thenReturn(true);

        Outcome outcome = sink().write(event("a1"));

        assertThat(outcome).isEqualTo(Outcome.STORED);
        verify(documents).upsert(eq(hint), any());
    }

    @Test
    void theStoredEntryHoldsTheIdTheKeyAndTheBodyOfTheEvent() throws Exception {
        String entryId = CouchbaseKeys.feedEntry(FEED, 1);
        when(documents.get(marker)).thenReturn(null, claim("a1", 1));
        when(documents.get(entryId)).thenReturn(null);
        when(documents.insert(eq(marker), any())).thenReturn(true);
        when(documents.insert(eq(entryId), any())).thenReturn(true);

        sink().write(event("a1"));

        ArgumentCaptor<JsonNode> entry = ArgumentCaptor.forClass(JsonNode.class);
        verify(documents).insert(eq(entryId), entry.capture());
        assertThat(entry.getValue().path("id").asText()).isEqualTo("a1");
        assertThat(entry.getValue().path("key").asText()).isEqualTo("k");
        assertThat(entry.getValue().path("body").toString()).isEqualTo("{\"type\":\"order\"}");
    }

    @Test
    void theNumberOfTheHintIsIncreasedForTheNextEvent() throws Exception {
        when(documents.get(hint)).thenReturn(document("{\"n\":4}"));
        when(documents.get(marker)).thenReturn(null, claim("a1", 5));
        when(documents.get(CouchbaseKeys.feedEntry(FEED, 5))).thenReturn(null);
        when(documents.insert(eq(CouchbaseKeys.feedEntry(FEED, 5)), any())).thenReturn(true);

        sink().write(event("a1"));

        verify(documents).insert(eq(marker), argThat(claim -> claim.path("n").asLong() == 5));
    }

    @Test
    void anEventThatIsAlreadyInTheFeedIsPresent() throws Exception {
        when(documents.get(marker)).thenReturn(claim("a1", 2));
        when(documents.get(CouchbaseKeys.feedEntry(FEED, 2))).thenReturn(entry("a1"));

        assertThat(sink().write(event("a1"))).isEqualTo(Outcome.PRESENT);
        verify(documents, never()).upsert(eq(hint), any());
    }

    @Test
    void aNumberTakenByAnotherEventMovesTheClaimToTheNextNumber() throws Exception {
        Found first = claim("a1", 1);
        when(documents.get(marker)).thenReturn(first, claim("a1", 2));
        when(documents.get(CouchbaseKeys.feedEntry(FEED, 1))).thenReturn(entry("other"));
        when(documents.replace(eq(marker), any(), eq(first))).thenReturn(true);
        when(documents.get(CouchbaseKeys.feedEntry(FEED, 2))).thenReturn(null);
        when(documents.insert(eq(CouchbaseKeys.feedEntry(FEED, 2)), any())).thenReturn(true);

        assertThat(sink().write(event("a1"))).isEqualTo(Outcome.STORED);
        verify(documents).replace(eq(marker), argThat(claim -> claim.path("n").asLong() == 2), eq(first));
    }

    @Test
    void aClaimThatAnotherWriterInsertedFirstIsReadAgain() throws Exception {
        when(documents.get(marker)).thenReturn(null, claim("a1", 1));
        when(documents.insert(eq(marker), any())).thenReturn(false);
        when(documents.get(CouchbaseKeys.feedEntry(FEED, 1))).thenReturn(null);
        when(documents.insert(eq(CouchbaseKeys.feedEntry(FEED, 1)), any())).thenReturn(true);

        assertThat(sink().write(event("a1"))).isEqualTo(Outcome.STORED);
        verify(documents, times(1)).insert(eq(marker), any());
    }

    @Test
    void anEntryThatAnotherWriterInsertedFirstEndsAsPresent() throws Exception {
        when(documents.get(marker)).thenReturn(claim("a1", 1));
        when(documents.get(CouchbaseKeys.feedEntry(FEED, 1))).thenReturn(null, entry("a1"));
        when(documents.insert(eq(CouchbaseKeys.feedEntry(FEED, 1)), any())).thenReturn(false);

        assertThat(sink().write(event("a1"))).isEqualTo(Outcome.PRESENT);
        verify(documents, never()).upsert(eq(hint), any());
    }

    @Test
    void aTemporaryErrorDropsTheSessionAndIsReportedAsTemporary() throws Exception {
        when(documents.get(marker)).thenThrow(new IllegalStateException("down"));
        CouchbaseFeedSink sink = sink();

        Throwable thrown = catchThrowable(() -> sink.write(event("a1")));

        assertThat(thrown).isInstanceOf(SinkFailure.class);
        assertThat(((SinkFailure) thrown).temporary()).isTrue();
        verify(session).reset();
    }

    @Test
    void aRefusedValueIsReportedAsPermanent() throws Exception {
        when(documents.get(marker)).thenThrow(mock(InvalidArgumentException.class));
        CouchbaseFeedSink sink = sink();

        Throwable thrown = catchThrowable(() -> sink.write(event("a1")));

        assertThat(thrown).isInstanceOf(SinkFailure.class);
        assertThat(((SinkFailure) thrown).temporary()).isFalse();
    }

    @Test
    void closeDropsTheSession() {
        sink().close();

        verify(session).reset();
    }
}
