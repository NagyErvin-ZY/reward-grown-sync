package dev.rewardlab.syncsoftware.it.model;

import java.util.List;

/** One source of a test route: its YAML form under {@code from}, the objects it needs, and how events enter it. */
public interface SourceFixture {

    /** The flow mapping under {@code from}, for example {@code { kafka: { topic: t } }}. */
    String fromYaml();

    /** Creates the topic, stream or table that the source reads. */
    void create() throws Exception;

    /** Writes the events into the source, in this order. */
    void seed(List<Row> rows) throws Exception;

    /** Deletes what the source created for the route. */
    void drop(String route, List<Row> rows) throws Exception;
}
