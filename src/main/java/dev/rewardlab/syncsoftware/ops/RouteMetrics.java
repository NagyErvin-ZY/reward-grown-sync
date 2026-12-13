package dev.rewardlab.syncsoftware.ops;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.json.Json;
import java.util.concurrent.atomic.AtomicLong;

/** The counters of one route, from the start of the process (SPEC section 9). */
public final class RouteMetrics {

    private final AtomicLong delivered = new AtomicLong();
    private final AtomicLong filtered = new AtomicLong();
    private final AtomicLong deadLettered = new AtomicLong();
    private final AtomicLong retries = new AtomicLong();
    private final AtomicLong lost = new AtomicLong();
    private final AtomicLong stopped = new AtomicLong();

    public void delivered() {
        delivered.incrementAndGet();
    }

    public void filtered() {
        filtered.incrementAndGet();
    }

    public void deadLettered() {
        deadLettered.incrementAndGet();
    }

    /** One attempt that failed with an error. */
    public void retry() {
        retries.incrementAndGet();
    }

    /** An event that could not reach the DLQ either. It is written to the log only. */
    public void lost() {
        lost.incrementAndGet();
    }

    public void stopped() {
        stopped.incrementAndGet();
    }

    public long lostCount() {
        return lost.get();
    }

    public long stoppedCount() {
        return stopped.get();
    }

    public ObjectNode toJson() {
        ObjectNode node = Json.newObject();
        node.put("delivered", delivered.get());
        node.put("filtered", filtered.get());
        node.put("dlq", deadLettered.get());
        node.put("retries", retries.get());
        return node;
    }
}
