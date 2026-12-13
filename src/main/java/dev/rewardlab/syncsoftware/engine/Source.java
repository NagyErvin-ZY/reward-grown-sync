package dev.rewardlab.syncsoftware.engine;

import java.util.List;

/**
 * A source of one route. Each system has its own implementation. A source connects on first use
 * and closes its connection after a failure, so the next call starts again.
 */
public interface Source extends AutoCloseable {

    /** The next items in lane order. The list is empty when nothing is ready. */
    List<Incoming> poll() throws Exception;

    /** Marks one item as done in the source. Called after the effect of the item is in the sink. */
    void commit(Incoming incoming) throws Exception;

    @Override
    void close();
}
