package dev.rewardlab.syncsoftware.couchbase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.couchbase.client.core.error.InvalidArgumentException;
import com.couchbase.client.core.error.ValueTooLargeException;
import dev.rewardlab.syncsoftware.engine.SinkFailure;
import org.junit.jupiter.api.Test;

class CouchbaseFailuresTest {

    @Test
    void anInvalidArgumentIsPermanent() {
        SinkFailure failure = CouchbaseFailures.translate(mock(InvalidArgumentException.class));

        assertThat(failure.temporary()).isFalse();
    }

    @Test
    void aValueThatIsTooLargeIsPermanent() {
        assertThat(CouchbaseFailures.translate(mock(ValueTooLargeException.class)).temporary()).isFalse();
    }

    @Test
    void anyOtherErrorIsTemporary() {
        assertThat(CouchbaseFailures.translate(new IllegalStateException("closed")).temporary()).isTrue();
    }
}
