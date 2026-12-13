package dev.rewardlab.syncsoftware.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.TextNode;
import dev.rewardlab.syncsoftware.engine.Event;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.json.PathExpr;
import dev.rewardlab.syncsoftware.ops.RouteMetrics;
import dev.rewardlab.syncsoftware.ops.Shutdown;
import dev.rewardlab.syncsoftware.spec.RetryPolicy;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import dev.rewardlab.syncsoftware.spec.SystemKind;
import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EventProcessorTest {

    private static final RetryPolicy FAST = new RetryPolicy(1, 2, 3);
    private static final Incoming VALID = new Incoming("a1", "k1", "{\"type\":\"order\"}", "p0", 7, true);

    private final Sink sink = mock(Sink.class);
    private final Sink deadLetters = mock(Sink.class);
    private final RouteMetrics metrics = new RouteMetrics();
    private final Shutdown shutdown = new Shutdown();

    private RouteSpec route() {
        return new RouteSpec("r", new SourceSpec(SystemKind.KAFKA, "in", null, 0),
                new SinkSpec(SystemKind.KAFKA, "out", false, null), null,
                Map.of(PathExpr.parse("$.type"), TextNode.valueOf("order")), null, null, FAST);
    }

    private EventProcessor processor(Sink dlq) {
        return new EventProcessor(route(), new Destinations(sink, dlq), metrics, shutdown);
    }

    private long metric(String name) {
        return metrics.toJson().get(name).asLong();
    }

    @Test
    void deliversAnEventThatPassesTheSteps() throws Exception {
        when(sink.write(any())).thenReturn(Outcome.STORED);

        processor(deadLetters).process(VALID);

        verify(sink).write(argThat(event -> event.id().equals("a1") && event.key().equals("k1")));
        assertThat(metric("delivered")).isEqualTo(1);
        assertThat(metric("retries")).isZero();
    }

    @Test
    void countsAFilteredItemAndWritesNothing() throws Exception {
        processor(deadLetters).process(new Incoming("a2", "k1", "{\"type\":\"other\"}", "p0", 8, true));

        verifyNoInteractions(sink, deadLetters);
        assertThat(metric("filtered")).isEqualTo(1);
    }

    @Test
    void sendsAParseFailureToTheDeadLetterWithItsError() throws Exception {
        when(deadLetters.write(any())).thenReturn(Outcome.STORED);

        processor(deadLetters).process(new Incoming("a1", "k1", "not json", "p0", 7, true));

        verify(deadLetters).write(argThat(dead -> dead.id().equals("dlq:r:a1")
                && dead.body().get("error").asText().equals("parse")));
        verify(sink, never()).write(any());
        assertThat(metric("dlq")).isEqualTo(1);
    }

    @Test
    void dropsAFailedItemWhenTheRouteHasNoDeadLetter() throws Exception {
        processor(null).process(new Incoming("a1", "k1", "not json", "p0", 7, true));

        verify(sink, never()).write(any());
        assertThat(metric("dlq")).isEqualTo(1);
    }

    @Test
    void retriesATemporaryFailureUntilTheSinkAccepts() throws Exception {
        when(sink.write(any())).thenThrow(SinkFailure.temporary(new IOException("down")))
                .thenReturn(Outcome.STORED);

        processor(deadLetters).process(VALID);

        verify(sink, times(2)).write(any());
        assertThat(metric("retries")).isEqualTo(1);
        assertThat(metric("delivered")).isEqualTo(1);
        verify(deadLetters, never()).write(any());
    }

    @Test
    void sendsAPermanentFailureToTheDeadLetterAfterTheAttempts() throws Exception {
        when(sink.write(any())).thenThrow(SinkFailure.permanent(new IllegalArgumentException("too large")));
        when(deadLetters.write(any())).thenReturn(Outcome.STORED);

        processor(deadLetters).process(VALID);

        verify(sink, times(3)).write(any());
        verify(deadLetters).write(argThat(dead -> dead.body().get("error").asText().equals("sink")));
        assertThat(metric("retries")).isEqualTo(3);
        assertThat(metric("dlq")).isEqualTo(1);
    }

    @Test
    void aPermanentFailureWithoutADeadLetterIsCountedAndDropped() throws Exception {
        when(sink.write(any())).thenThrow(SinkFailure.permanent(new IllegalArgumentException("too large")));

        assertThatCode(() -> processor(null).process(VALID)).doesNotThrowAnyException();

        verify(sink, times(3)).write(any());
        assertThat(metric("dlq")).isEqualTo(1);
    }

    @Test
    void sendsARejectedValueToTheDeadLetterWithTheValueError() throws Exception {
        when(sink.write(any())).thenReturn(Outcome.VALUE_REJECTED);
        when(deadLetters.write(any())).thenReturn(Outcome.STORED);

        processor(deadLetters).process(VALID);

        verify(deadLetters).write(argThat(dead -> dead.body().get("error").asText().equals("value")));
        assertThat(metric("delivered")).isZero();
    }

    @Test
    void countsAnItemAsLostWhenTheDeadLetterCannotBeWritten() throws Exception {
        when(deadLetters.write(any())).thenThrow(SinkFailure.permanent(new IllegalArgumentException("refused")));

        processor(deadLetters).process(new Incoming("a1", "k1", "not json", "p0", 7, true));

        assertThat(metrics.lostCount()).isEqualTo(1);
        verify(deadLetters, times(3)).write(any());
    }

    @Test
    void stopsAtOnceWhenAStopIsRequestedDuringARetry() throws Exception {
        when(sink.write(any())).thenThrow(SinkFailure.temporary(new IOException("down")));
        shutdown.request();

        assertThatThrownBy(() -> processor(deadLetters).process(VALID)).isInstanceOf(Shutdown.Stopped.class);
    }

    @Test
    void theDeadLetterEventKeepsTheKeyOfTheItem() {
        Event dead = DeadLetter.of("r", VALID, "parse", "k1");

        assertThat(dead.key()).isEqualTo("k1");
    }
}
