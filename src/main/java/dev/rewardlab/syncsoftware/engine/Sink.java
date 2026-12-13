package dev.rewardlab.syncsoftware.engine;


/**
 * A sink of one route. Each system has its own implementation. A sink connects on first use and
 * closes its connection after a failure, so the next call starts again.
 */
public interface Sink extends AutoCloseable {

    /**
     * Writes one event. Throws SinkFailure when the write did not happen.
     * An append sink keeps each id once; an apply sink changes its state once for each lane position.
     */
    Outcome write(Event event) throws SinkFailure;

    @Override
    void close();
}
