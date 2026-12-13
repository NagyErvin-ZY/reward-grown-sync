package dev.rewardlab.syncsoftware.it.model;

import java.util.List;

/** One sink of a test route: its YAML form under {@code to}, the objects it needs, and how its content is read. */
public interface SinkFixture {

    /** The flow mapping under {@code to}, for example {@code { kafka: { topic: t } }}. */
    String toYaml();

    /** Creates the topic, stream or table that the sink writes. */
    void create() throws Exception;

    /**
     * The content of the sink as canonical lines. An append sink gives {@code id|key|body} for each entry, in order.
     * An apply sink gives {@code key|count|sum|last} for each state that exists.
     */
    List<String> read(List<Row> rows) throws Exception;

    /** Deletes what the sink created for the route. */
    void drop(String route, List<Row> rows) throws Exception;
}
