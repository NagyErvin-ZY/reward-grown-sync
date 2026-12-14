package dev.rewardlab.syncsoftware.couchbase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.json.Json;
import java.io.IOException;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CouchbaseApplySinkTest {

    private static final String DOCUMENT = CouchbaseKeys.applyDocument("prefix", "k1");

    private final CouchbaseSession session = mock(CouchbaseSession.class);
    private final CouchbaseDocuments documents = mock(CouchbaseDocuments.class);

    private CouchbaseApplySink sink() {
        when(session.documents()).thenReturn(documents);
        return new CouchbaseApplySink(session, "r", "prefix");
    }

    /** The event at position 7 of lane p0, with the delta 5. */
    private static Event event() throws Exception {
        return new Event("a1", "k1", Json.parseObject("{\"type\":\"order\"}"), "p0", 7, 5);
    }

    private static Found document(String text) throws Exception {
        return new Found(text, Json.parse(text), 1L, Optional.empty());
    }

    private static Found state(String text) throws Exception {
        return document(text);
    }

    @Test
    void aNewKeyGetsAStateWithTheEventAndItsPosition() throws Exception {
        when(documents.get(DOCUMENT)).thenReturn(null);
        when(documents.insert(eq(DOCUMENT), any())).thenReturn(true);

        assertThat(sink().write(event())).isEqualTo(Outcome.STORED);
        verify(documents).insert(eq(DOCUMENT), argThat(state -> state.path("count").asLong() == 1
                && state.path("sum").asLong() == 5
                && state.path("last").path("type").asText().equals("order")
                && state.path("_sync").path("r").path("p0").asLong() == 7));
    }

    @Test
    void aStateThatAnotherWriterCreatedFirstIsUpdated() throws Exception {
        Found existing = state("{\"sum\":3,\"count\":1}");
        when(documents.get(DOCUMENT)).thenReturn(null, existing);
        when(documents.insert(eq(DOCUMENT), any())).thenReturn(false);
        when(documents.replace(eq(DOCUMENT), any(), eq(existing))).thenReturn(true);

        assertThat(sink().write(event())).isEqualTo(Outcome.STORED);
        verify(documents).replace(eq(DOCUMENT), argThat(state -> state.path("sum").asLong() == 8
                && state.path("count").asLong() == 2), eq(existing));
    }

    @Test
    void aPositionThatIsAlreadyAppliedIsPresent() throws Exception {
        when(documents.get(DOCUMENT)).thenReturn(state("{\"sum\":3,\"count\":1,\"_sync\":{\"r\":{\"p0\":7}}}"));

        assertThat(sink().write(event())).isEqualTo(Outcome.PRESENT);
        verify(documents, never()).replace(any(), any(), any());
    }

    @Test
    void aSumThatDoesNotFitIsRejectedWithoutAWrite() throws Exception {
        when(documents.get(DOCUMENT)).thenReturn(state("{\"sum\":" + Long.MAX_VALUE + ",\"count\":1}"));

        assertThat(sink().write(event())).isEqualTo(Outcome.VALUE_REJECTED);
        verify(documents, never()).replace(any(), any(), any());
    }

    @Test
    void aReplaceThatLostARaceIsReadAgainAndFindsThePosition() throws Exception {
        Found before = state("{\"sum\":3,\"count\":1}");
        when(documents.get(DOCUMENT)).thenReturn(before,
                state("{\"sum\":8,\"count\":2,\"_sync\":{\"r\":{\"p0\":7}}}"));
        when(documents.replace(any(), any(), any())).thenReturn(false);

        assertThat(sink().write(event())).isEqualTo(Outcome.PRESENT);
        verify(documents).replace(eq(DOCUMENT), any(), eq(before));
    }

    @Test
    void aStateThatIsNotAnObjectIsATemporaryErrorAndDropsTheSession() throws Exception {
        when(documents.get(DOCUMENT)).thenReturn(document("[1]"));
        CouchbaseApplySink sink = sink();

        Throwable thrown = catchThrowable(() -> sink.write(event()));

        assertThat(thrown).isInstanceOf(SinkFailure.class);
        assertThat(((SinkFailure) thrown).temporary()).isTrue();
        verify(session).reset();
    }

    @Test
    void aFailedReadIsATemporaryErrorAndDropsTheSession() throws Exception {
        when(documents.get(DOCUMENT)).thenThrow(new IllegalStateException("down"));
        CouchbaseApplySink sink = sink();

        Throwable thrown = catchThrowable(() -> sink.write(event()));

        assertThat(thrown).isInstanceOf(SinkFailure.class);
        assertThat(((SinkFailure) thrown).temporary()).isTrue();
        verify(session).reset();
    }

    @Test
    void aSyncFieldThatIsNotAnObjectIsReplacedByAnObjectWithThePosition() throws Exception {
        when(documents.get(DOCUMENT)).thenReturn(state("{\"sum\":3,\"count\":1,\"_sync\":5}"));
        when(documents.replace(eq(DOCUMENT), any(), any())).thenReturn(true);

        assertThat(sink().write(event())).isEqualTo(Outcome.STORED);
        verify(documents).replace(eq(DOCUMENT), argThat(state -> state.path("_sync").path("r").path("p0").asLong() == 7),
                any());
    }

    @Test
    void aRouteRecordThatIsNotAnObjectIsReplacedByAnObjectWithThePosition() throws Exception {
        when(documents.get(DOCUMENT)).thenReturn(state("{\"sum\":3,\"count\":1,\"_sync\":{\"r\":5}}"));
        when(documents.replace(eq(DOCUMENT), any(), any())).thenReturn(true);

        assertThat(sink().write(event())).isEqualTo(Outcome.STORED);
        verify(documents).replace(eq(DOCUMENT), argThat(state -> state.path("_sync").path("r").path("p0").asLong() == 7),
                any());
    }

    @Test
    void closeDropsTheSession() {
        sink().close();

        verify(session).reset();
    }
}
