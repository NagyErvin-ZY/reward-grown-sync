package dev.rewardlab.syncsoftware.couchbase;

import com.couchbase.client.java.Bucket;
import com.couchbase.client.java.Cluster;
import dev.rewardlab.syncsoftware.ops.Quietly;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.time.Duration;

/** One Couchbase cluster connection with the default collection of the bucket, opened on first use. */
public final class CouchbaseSession {

    private static final Duration READY_WAIT = Duration.ofSeconds(10);

    private final Connections.Couchbase settings;
    private Cluster cluster;
    private CouchbaseDocuments documents;

    public CouchbaseSession(Connections.Couchbase settings) {
        this.settings = settings;
    }

    public CouchbaseDocuments documents() {
        if (documents == null) {
            open();
        }
        return documents;
    }

    /** Drops the connection after a failure. The next call to documents() opens a new one. */
    public void reset() {
        Cluster closing = cluster;
        cluster = null;
        documents = null;
        if (closing != null) {
            Quietly.attempt(closing::disconnect);
        }
    }

    private void open() {
        Cluster opened = Cluster.connect(settings.connection(), settings.user(), settings.password());
        try {
            Bucket bucket = opened.bucket(settings.bucket());
            bucket.waitUntilReady(READY_WAIT);
            documents = new CouchbaseDocuments(bucket.defaultCollection());
            cluster = opened;
        } catch (RuntimeException failure) {
            Quietly.attempt(opened::disconnect);
            throw failure;
        }
    }
}
