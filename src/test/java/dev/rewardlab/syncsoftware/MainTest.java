package dev.rewardlab.syncsoftware;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import dev.rewardlab.syncsoftware.ops.RouteMetrics;
import dev.rewardlab.syncsoftware.ops.Shutdown;
import dev.rewardlab.syncsoftware.spec.Config;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Signal;

class MainTest {

    @TempDir
    Path dir;

    /** A daemon thread that is still alive for longer than any test waits. */
    private static Thread busyThread() {
        Thread thread = new Thread(() -> sleep(5000));
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    @Test
    void joinUntilWaitsForTheThreadUntilTheDeadline() {
        Thread busy = busyThread();
        long deadline = System.currentTimeMillis() + 300;

        Main.joinUntil(busy, deadline);

        assertThat(System.currentTimeMillis()).isGreaterThanOrEqualTo(deadline);
        assertThat(busy.isAlive()).isTrue();
    }

    @Test
    void joinUntilReturnsAtOnceWhenTheDeadlineHasPassed() {
        Thread busy = busyThread();
        long started = System.currentTimeMillis();

        Main.joinUntil(busy, started - 1000);

        assertThat(System.currentTimeMillis() - started).isLessThan(1000);
        assertThat(busy.isAlive()).isTrue();
    }

    @Test
    void joinUntilDoesNotWaitWhenTheDeadlineIsNow() {
        Thread busy = busyThread();
        long started = System.currentTimeMillis();

        Main.joinUntil(busy, started);

        assertThat(System.currentTimeMillis() - started).isLessThan(1000);
        assertThat(busy.isAlive()).isTrue();
    }

    @Test
    void anInterruptWhileWaitingIsKeptForTheCaller() {
        Thread busy = busyThread();
        Thread.currentThread().interrupt();
        try {
            Main.joinUntil(busy, System.currentTimeMillis() + 10_000);

            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void noStatsThreadIsStartedWithoutAStatsFile() {
        Config config = new Config(null, null, List.of());

        assertThat(Main.startStats(config, Map.of(), new Shutdown())).isNull();
    }

    @Test
    void aStatsThreadWritesTheStatsFileUntilTheStopIsRequested() throws Exception {
        Path file = dir.resolve("stats.json");
        Shutdown shutdown = new Shutdown();
        Config config = new Config(file, null, List.of());

        Thread stats = Main.startStats(config, Map.of("orders", new RouteMetrics()), shutdown);

        assertThat(stats.getName()).isEqualTo("stats");
        waitUntil(() -> Files.exists(file));
        assertThat(Files.readString(file)).contains("\"orders\"");
        shutdown.request();
        stats.join(5000);
        assertThat(stats.isAlive()).isFalse();
    }

    @Test
    void theFinalStatsAreWrittenWhenThereIsAStatsFile() throws Exception {
        Path file = dir.resolve("final.json");
        Config config = new Config(file, null, List.of());

        Main.writeFinalStats(config, Map.of("orders", new RouteMetrics()), new Shutdown());

        assertThat(Files.readString(file)).contains("\"orders\"");
    }

    @Test
    void writingTheFinalStatsWithoutAStatsFileDoesNothing() {
        Config config = new Config(null, null, List.of());

        assertThatCode(() -> Main.writeFinalStats(config, Map.of(), new Shutdown())).doesNotThrowAnyException();
    }

    @Test
    void aStopSignalRequestsAStopOfEveryRoute() {
        Shutdown shutdown = new Shutdown();

        Main.stopHandler(shutdown).handle(new Signal("TERM"));

        assertThat(shutdown.requested()).isTrue();
    }
}
