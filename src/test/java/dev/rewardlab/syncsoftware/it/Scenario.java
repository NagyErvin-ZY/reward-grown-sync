package dev.rewardlab.syncsoftware.it;

import dev.rewardlab.syncsoftware.it.kafka.KafkaTestClient;
import dev.rewardlab.syncsoftware.it.model.Events;
import dev.rewardlab.syncsoftware.it.model.SinkFixture;
import dev.rewardlab.syncsoftware.it.model.SourceFixture;
import dev.rewardlab.syncsoftware.it.model.TestNames;
import dev.rewardlab.syncsoftware.it.postgres.PostgresTestClient;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** One route from a source kind to a sink kind, fed with the events of {@link Events}. */
final class Scenario {

    private final SourceKind sourceKind;
    private final SinkKind sinkKind;
    private final String route = TestNames.lower("route");
    private final SourceFixture source;
    private final SinkFixture sink;

    Scenario(SourceKind sourceKind, SinkKind sinkKind) {
        this.sourceKind = sourceKind;
        this.sinkKind = sinkKind;
        this.source = sourceKind.fixture();
        this.sink = sinkKind.fixture();
    }

    String config(Path statsFile) {
        return Yaml.document(statsFile, Yaml.route(route, source.fromYaml(), sink.toYaml(), null));
    }

    void setUp() throws Exception {
        source.create();
        sink.create();
        source.seed(Events.ALL);
    }

    /** Deletes the objects of the source and the sink, and the private state of the route. */
    void tearDown() throws Exception {
        source.drop(route, Events.ALL);
        sink.drop(route, Events.ALL);
        if (sourceKind == SourceKind.KAFKA) {
            KafkaTestClient.deleteGroup("sync." + route);
        }
        if (sourceKind == SourceKind.POSTGRES || sinkKind == SinkKind.POSTGRES_APPLY) {
            PostgresTestClient.deleteCursors(route);
        }
    }

    /**
     * The content of the sink now. A Kafka sink can hold a copy of a record after a crash (SPEC section 6),
     * so identical copies count once.
     */
    List<String> actual() throws Exception {
        List<String> lines = sink.read(Events.ALL);
        if (sinkKind == SinkKind.KAFKA) {
            return new ArrayList<>(new LinkedHashSet<>(lines));
        }
        return lines;
    }

    List<String> expected() {
        return sinkKind.apply() ? Events.applyLines() : Events.appendLines();
    }
}
