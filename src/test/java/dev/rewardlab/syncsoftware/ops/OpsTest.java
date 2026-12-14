package dev.rewardlab.syncsoftware.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import dev.rewardlab.syncsoftware.json.Json;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of the small operations classes: metrics, the stop request, the statistics file and quiet cleanup. */
class OpsTest {

    @Test
    void metricsCountEachOutcomeInTheJsonFields() {
        RouteMetrics metrics = new RouteMetrics();
        metrics.delivered();
        metrics.delivered();
        metrics.filtered();
        metrics.deadLettered();
        metrics.retry();
        metrics.lost();
        metrics.stopped();

        JsonNode json = metrics.toJson();

        assertThat(json.get("delivered").asLong()).isEqualTo(2);
        assertThat(json.get("filtered").asLong()).isEqualTo(1);
        assertThat(json.get("dlq").asLong()).isEqualTo(1);
        assertThat(json.get("retries").asLong()).isEqualTo(1);
        assertThat(metrics.lostCount()).isEqualTo(1);
        assertThat(metrics.stoppedCount()).isEqualTo(1);
    }

    @Test
    void aNewShutdownIsNotRequestedAndABackoffPassesThrough() {
        Shutdown shutdown = new Shutdown();

        assertThat(shutdown.requested()).isFalse();
        assertThatCode(() -> shutdown.backoff(1)).doesNotThrowAnyException();
    }

    @Test
    void aRequestStopsWaitingAndMakesABackoffThrow() {
        Shutdown shutdown = new Shutdown();
        shutdown.request();

        assertThat(shutdown.requested()).isTrue();
        shutdown.awaitRequest();
        shutdown.pause(60_000);
        assertThatThrownBy(() -> shutdown.backoff(1)).isInstanceOf(Shutdown.Stopped.class);
    }

    @Test
    void aBackoffWaitsForTheWholeDelayWhenNoStopIsRequested() {
        Shutdown shutdown = new Shutdown();
        long started = System.nanoTime();

        shutdown.backoff(200);

        assertThat(System.nanoTime() - started).isGreaterThanOrEqualTo(TimeUnit.MILLISECONDS.toNanos(200));
    }

    @Test
    void aWaitForARequestSleepsInsteadOfUsingTheProcessor() throws Exception {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        assumeTrue(threads.isThreadCpuTimeSupported());
        Shutdown shutdown = new Shutdown();
        Thread waiter = new Thread(shutdown::awaitRequest);
        waiter.setDaemon(true);
        waiter.start();

        Thread.sleep(500);
        long cpuMillis = TimeUnit.NANOSECONDS.toMillis(threads.getThreadCpuTime(waiter.getId()));
        shutdown.request();
        waiter.join(5000);

        assertThat(cpuMillis).isLessThan(100);
        assertThat(waiter.isAlive()).isFalse();
    }

    @Test
    void theWriterPausesBetweenTheWritesInsteadOfWritingInALoop(@TempDir Path directory) throws Exception {
        Shutdown shutdown = new Shutdown();
        StatsWriter writer = spy(new StatsWriter(directory.resolve("stats.json"), Map.of(), shutdown));
        Thread thread = new Thread(writer);
        thread.start();

        Thread.sleep(1500);
        shutdown.request();
        thread.join(10_000);

        verify(writer, atMost(3)).write();
    }

    @Test
    void anInterruptDuringAPauseIsKeptForTheCaller() {
        Thread.currentThread().interrupt();
        try {
            new Shutdown().pause(10_000);

            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void theStatisticsFileHoldsTheCountersOfEachRoute(@TempDir Path directory) throws IOException {
        RouteMetrics metrics = new RouteMetrics();
        metrics.delivered();
        Path file = directory.resolve("stats.json");

        new StatsWriter(file, Map.of("r1", metrics), new Shutdown()).write();

        JsonNode json = Json.parse(Files.readString(file));
        assertThat(json.path("routes").path("r1").path("delivered").asLong()).isEqualTo(1);
        assertThat(Files.exists(directory.resolve("stats.json.tmp"))).isFalse();
    }

    @Test
    void aFailedStatisticsWriteDoesNotThrow(@TempDir Path directory) {
        Path file = directory.resolve("missing").resolve("stats.json");

        assertThatCode(() -> new StatsWriter(file, Map.of(), new Shutdown()).write()).doesNotThrowAnyException();
        assertThat(Files.exists(file)).isFalse();
    }

    @Test
    void theWriterRunsUntilAStopIsRequested(@TempDir Path directory) throws Exception {
        Shutdown shutdown = new Shutdown();
        Path file = directory.resolve("stats.json");
        Thread writer = new Thread(new StatsWriter(file, Map.of(), shutdown));
        writer.start();
        for (int waited = 0; !Files.exists(file) && waited < 500; waited++) {
            Thread.sleep(10);
        }

        shutdown.request();
        writer.join(10_000);

        assertThat(Files.exists(file)).isTrue();
        assertThat(writer.isAlive()).isFalse();
    }

    @Test
    void theWriterWritesNothingWhenAStopIsAlreadyRequested(@TempDir Path directory) {
        Shutdown shutdown = new Shutdown();
        shutdown.request();
        Path file = directory.resolve("stats.json");

        new StatsWriter(file, Map.of(), shutdown).run();

        assertThat(Files.exists(file)).isFalse();
    }

    @Test
    void quietlyRunsTheStepAndSwallowsItsFailure() {
        AtomicBoolean ran = new AtomicBoolean();

        Quietly.attempt(() -> ran.set(true));
        assertThat(ran).isTrue();

        assertThatCode(() -> Quietly.attempt(() -> {
            throw new IOException("close failed");
        })).doesNotThrowAnyException();
    }
}
