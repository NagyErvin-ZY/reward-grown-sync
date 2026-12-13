package dev.rewardlab.syncsoftware.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Every source kind to every sink kind: 24 routes. Each route is killed with SIGKILL once and started again. */
class SyncMatrixIT {

    private static final Duration DELIVERY_LIMIT = Duration.ofSeconds(60);

    static Stream<Arguments> combinations() {
        return Arrays.stream(SourceKind.values())
                .flatMap(source -> Arrays.stream(SinkKind.values()).map(sink -> Arguments.of(source, sink)));
    }

    @ParameterizedTest(name = "{0} to {1}")
    @MethodSource("combinations")
    void eachEventReachesTheSinkOnceAcrossAKill(SourceKind source, SinkKind sink, @TempDir Path directory)
            throws Exception {
        Scenario scenario = new Scenario(source, sink);
        try {
            scenario.setUp();
            try (ProgramRun run = new ProgramRun(directory, scenario.config(directory.resolve("stats.json")))) {
                run.start();
                Waiting.until("the first delivery", () -> !scenario.actual().isEmpty(), DELIVERY_LIMIT);
                run.kill();
                run.start();
                Waiting.until("the second start", run::ready, DELIVERY_LIMIT);
                Waiting.until("every delivery", () -> scenario.actual().equals(scenario.expected()), DELIVERY_LIMIT);
                assertThat(run.terminate(Duration.ofSeconds(10))).isZero();
                assertThat(scenario.actual()).containsExactlyElementsOf(scenario.expected());
            }
        } finally {
            scenario.tearDown();
        }
    }
}
