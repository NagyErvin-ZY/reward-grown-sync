package dev.rewardlab.syncsoftware.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.rewardlab.syncsoftware.engine.EndpointFactory;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.engine.Outcome;
import dev.rewardlab.syncsoftware.engine.Sink;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import dev.rewardlab.syncsoftware.engine.Source;
import dev.rewardlab.syncsoftware.ops.RouteMetrics;
import dev.rewardlab.syncsoftware.ops.Shutdown;
import dev.rewardlab.syncsoftware.spec.RetryPolicy;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import dev.rewardlab.syncsoftware.spec.SystemKind;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RouteRunnerTest {

    private static final RetryPolicy FAST = new RetryPolicy(1, 2, 3);
    private static final Incoming ITEM = new Incoming("a1", "k1", "{\"type\":\"order\"}", "p0", 0, true);

    private final EndpointFactory endpoints = mock(EndpointFactory.class);
    private final Source source = mock(Source.class);
    private final Sink sink = mock(Sink.class);
    private final Shutdown shutdown = new Shutdown();
    private final RouteMetrics metrics = new RouteMetrics();

    private RouteRunner runner() throws IOException {
        return runner(shutdown);
    }

    private RouteRunner runner(Shutdown stop) throws IOException {
        when(endpoints.source(any())).thenReturn(source);
        when(endpoints.sink(any(), anyString())).thenReturn(sink);
        RouteSpec route = new RouteSpec("r", new SourceSpec(SystemKind.KAFKA, "in", null, 0),
                new SinkSpec(SystemKind.KAFKA, "out", false, null), null, Map.of(), null, null, FAST);
        return new RouteRunner(route, endpoints, stop, metrics);
    }

    private void stopWhenPolledAgain() throws Exception {
        when(source.poll()).thenReturn(List.of(ITEM)).thenAnswer(invocation -> {
            shutdown.request();
            return List.of();
        });
    }

    @Test
    void readsEachItemWritesItCommitsItAndClosesBothEnds() throws Exception {
        stopWhenPolledAgain();
        when(sink.write(any())).thenReturn(Outcome.STORED);

        runner().run();

        verify(sink).write(any());
        verify(source).commit(ITEM);
        verify(source).close();
        verify(sink).close();
        assertThat(metrics.toJson().get("delivered").asLong()).isEqualTo(1);
    }

    @Test
    void aFailedPollIsCountedAndTheRouteKeepsReading() throws Exception {
        when(source.poll()).thenThrow(new IOException("down")).thenAnswer(invocation -> {
            shutdown.request();
            return List.of();
        });

        runner().run();

        assertThat(metrics.toJson().get("retries").asLong()).isEqualTo(1);
    }

    @Test
    void aFailedPollPausesForTheBackoffBeforeTheNextRead() throws Exception {
        Shutdown stoppable = mock(Shutdown.class);
        when(stoppable.requested()).thenReturn(false, true);
        when(source.poll()).thenThrow(new IOException("down"));

        runner(stoppable).run();

        verify(stoppable).pause(FAST.backoffMs());
    }

    @Test
    void anEmptyPollPausesBeforeTheNextRead() throws Exception {
        Shutdown stoppable = mock(Shutdown.class);
        when(stoppable.requested()).thenReturn(false, true);
        when(source.poll()).thenReturn(List.of());

        runner(stoppable).run();

        verify(stoppable).pause(anyLong());
    }

    @Test
    void itemsAreProcessedWithoutAnIdlePause() throws Exception {
        Shutdown stoppable = mock(Shutdown.class);
        when(stoppable.requested()).thenReturn(false, true);
        when(source.poll()).thenReturn(List.of(ITEM));
        when(sink.write(any())).thenReturn(Outcome.STORED);

        runner(stoppable).run();

        verify(stoppable, never()).pause(anyLong());
        verify(source).commit(ITEM);
    }

    @Test
    void aFailedCommitIsCountedAndTheRouteKeepsReading() throws Exception {
        stopWhenPolledAgain();
        when(sink.write(any())).thenReturn(Outcome.STORED);
        doThrow(new IOException("commit lost")).when(source).commit(any());

        runner().run();

        assertThat(metrics.toJson().get("retries").asLong()).isEqualTo(1);
        assertThat(metrics.toJson().get("delivered").asLong()).isEqualTo(1);
    }

    @Test
    void aStopDuringARetryEndsTheRouteAndIsCounted() throws Exception {
        when(source.poll()).thenReturn(List.of(ITEM));
        when(sink.write(any())).thenAnswer(invocation -> {
            shutdown.request();
            throw SinkFailure.temporary(new IOException("down"));
        });

        runner().run();

        assertThat(metrics.stoppedCount()).isEqualTo(1);
        verify(source, org.mockito.Mockito.never()).commit(any());
    }
}
