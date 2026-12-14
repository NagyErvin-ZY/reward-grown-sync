package dev.rewardlab.syncsoftware.couchbase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.couchbase.client.java.Bucket;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.Collection;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class CouchbaseSessionTest {

    private static final Connections.Couchbase SETTINGS =
            new Connections.Couchbase("couchbase://127.0.0.1", "Administrator", "password", "sync");

    private final Cluster cluster = mock(Cluster.class);
    private final Bucket bucket = mock(Bucket.class);
    private final Collection collection = mock(Collection.class);

    /** Makes Cluster.connect return the cluster mock, whose bucket is the bucket mock. The handle must be closed. */
    private MockedStatic<Cluster> clusterConnects() {
        when(cluster.bucket("sync")).thenReturn(bucket);
        when(bucket.defaultCollection()).thenReturn(collection);
        MockedStatic<Cluster> clusters = mockStatic(Cluster.class);
        clusters.when(() -> Cluster.connect("couchbase://127.0.0.1", "Administrator", "password")).thenReturn(cluster);
        return clusters;
    }

    @Test
    void theFirstUseOpensTheClusterAndWaitsForTheBucketBeforeItGivesOutTheDocuments() {
        try (MockedStatic<Cluster> clusters = clusterConnects()) {
            CouchbaseDocuments documents = new CouchbaseSession(SETTINGS).documents();

            assertThat(documents).isNotNull();
            clusters.verify(() -> Cluster.connect("couchbase://127.0.0.1", "Administrator", "password"));
        }

        verify(bucket).waitUntilReady(any(Duration.class));
    }

    @Test
    void laterCallsGiveOutTheSameDocumentsWithoutOpeningAnotherCluster() {
        try (MockedStatic<Cluster> clusters = clusterConnects()) {
            CouchbaseSession session = new CouchbaseSession(SETTINGS);
            CouchbaseDocuments first = session.documents();

            assertThat(session.documents()).isSameAs(first);

            clusters.verify(() -> Cluster.connect(
                    "couchbase://127.0.0.1", "Administrator", "password"), times(1));
        }
    }

    @Test
    void resetDisconnectsTheClusterAndTheNextCallOpensANewOne() {
        try (MockedStatic<Cluster> clusters = clusterConnects()) {
            CouchbaseSession session = new CouchbaseSession(SETTINGS);
            session.documents();

            session.reset();
            assertThat(session.documents()).isNotNull();

            clusters.verify(() -> Cluster.connect(
                    "couchbase://127.0.0.1", "Administrator", "password"), times(2));
        }

        verify(cluster).disconnect();
    }

    @Test
    void aFailedBucketWaitDisconnectsTheClusterAndRethrowsTheFailure() {
        doThrow(new IllegalStateException("bucket not found")).when(bucket).waitUntilReady(any(Duration.class));

        try (MockedStatic<Cluster> clusters = clusterConnects()) {
            CouchbaseSession session = new CouchbaseSession(SETTINGS);

            assertThatThrownBy(session::documents)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("bucket not found");
        }

        verify(cluster).disconnect();
    }

    @Test
    void resetOfASessionThatNeverConnectedDoesNothing() {
        assertThatCode(() -> new CouchbaseSession(SETTINGS).reset()).doesNotThrowAnyException();
    }
}
