package dev.rewardlab.syncsoftware;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.rewardlab.syncsoftware.json.Json;
import dev.rewardlab.syncsoftware.ops.RouteMetrics;
import dev.rewardlab.syncsoftware.ops.Shutdown;
import dev.rewardlab.syncsoftware.spec.Config;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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

    private static void waitUntil(Callable<Boolean> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.call() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertThat(condition.call()).isTrue();
    }

    /**
     * A configuration with one route. Its NATS source and its Kafka sink point at port 1, where nothing listens,
     * so the route fails every read and never writes. The statistics file is optional.
     */
    private Path writeConfig(String name, Path statsFile) throws IOException {
        String stats = statsFile == null ? "" : "stats_file: \"" + statsFile + "\"\n";
        Path file = dir.resolve(name);
        Files.writeString(file, """
                connections:
                  nats: { url: "nats://127.0.0.1:1" }
                  kafka: { bootstrap: "127.0.0.1:1" }
                """ + stats + """
                routes:
                  - name: orders
                    from: { nats: { stream: orders_stream, subject: orders.created } }
                    to: { kafka: { topic: out } }
                """);
        return file;
    }

    private static PrintStream quietErrors() {
        return new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8);
    }

    /** Runs the program in a daemon thread. The task holds its exit code when the run ends. */
    private static FutureTask<Integer> runInBackground(Path configFile, Shutdown shutdown) {
        String[] args = {configFile.toString()};
        FutureTask<Integer> task = new FutureTask<>(() -> Main.run(args, shutdown, quietErrors()));
        Thread thread = new Thread(task, "program-under-test");
        thread.setDaemon(true);
        thread.start();
        return task;
    }

    private static long retriesOf(Path statsFile) throws IOException {
        return Json.parse(Files.readString(statsFile)).at("/routes/orders/retries").asLong();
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

    @Test
    void aRunWithoutAConfigPathReturnsCodeTwoAndSaysWhatIsMissing() {
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8);

        int code = Main.run(new String[0], new Shutdown(), err);

        assertThat(code).isEqualTo(2);
        assertThat(errors.toString(StandardCharsets.UTF_8))
                .contains("config error: the program needs one path to a YAML file");
    }

    @Test
    void aRunWithTwoConfigPathsReturnsCodeTwo() {
        int code = Main.run(new String[] {"a.yaml", "b.yaml"}, new Shutdown(), quietErrors());

        assertThat(code).isEqualTo(2);
    }

    @Test
    void aConfigFileThatIsMissingReturnsCodeTwoAndNamesTheProblem() {
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8);
        String[] args = {dir.resolve("missing.yaml").toString()};

        int code = Main.run(args, new Shutdown(), err);

        assertThat(code).isEqualTo(2);
        assertThat(errors.toString(StandardCharsets.UTF_8)).contains("config error: the file is not readable YAML");
    }

    @Test
    void aStopRequestedBeforeTheRunEndsItWithCodeZeroAndWritesTheFinalStatsOfEachRoute() throws Exception {
        Path stats = dir.resolve("final.json");
        Shutdown shutdown = new Shutdown();
        shutdown.request();

        int code = Main.run(new String[] {writeConfig("config.yaml", stats).toString()}, shutdown, quietErrors());

        assertThat(code).isZero();
        assertThat(Files.readString(stats)).contains("\"orders\"");
    }

    @Test
    void aRunWithoutAStatsFileStopsWithCodeZero() throws Exception {
        Shutdown shutdown = new Shutdown();
        shutdown.request();

        int code = Main.run(new String[] {writeConfig("config.yaml", null).toString()}, shutdown, quietErrors());

        assertThat(code).isZero();
    }

    @Test
    void theRunStaysUpLongerThanTheStopWaitUntilAStopIsRequested() throws Exception {
        Shutdown shutdown = new Shutdown();
        FutureTask<Integer> program = runInBackground(writeConfig("config.yaml", null), shutdown);
        try {
            assertThatThrownBy(() -> program.get(7, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);

            shutdown.request();
            assertThat(program.get(20, TimeUnit.SECONDS)).isZero();
        } finally {
            shutdown.request();
        }
    }

    @Test
    void aRouteReadsItsSourceAndCountsEachFailedRead() throws Exception {
        Path stats = dir.resolve("stats.json");
        Shutdown shutdown = new Shutdown();
        FutureTask<Integer> program = runInBackground(writeConfig("config.yaml", stats), shutdown);
        try {
            waitUntil(() -> Files.exists(stats) && retriesOf(stats) >= 1);
        } finally {
            shutdown.request();
        }

        assertThat(program.get(20, TimeUnit.SECONDS)).isZero();
    }

    @Test
    void theFinalStatsAreWrittenWhenTheRunStops() throws Exception {
        Path stats = dir.resolve("stats.json");
        Shutdown shutdown = new Shutdown();
        FutureTask<Integer> program = runInBackground(writeConfig("config.yaml", stats), shutdown);
        try {
            waitUntil(() -> Files.exists(stats));
            Files.delete(stats);
        } finally {
            shutdown.request();
        }

        assertThat(program.get(20, TimeUnit.SECONDS)).isZero();
        assertThat(Files.readString(stats)).contains("\"orders\"");
    }
}
