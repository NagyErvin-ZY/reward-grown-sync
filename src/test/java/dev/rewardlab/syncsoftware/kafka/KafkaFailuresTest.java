package dev.rewardlab.syncsoftware.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import dev.rewardlab.syncsoftware.engine.SinkFailure;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;

class KafkaFailuresTest {

    @Test
    void aBrokerRefusalThatIsNotRetriableIsPermanent() {
        SinkFailure failure = KafkaFailures.translate(new RecordTooLargeException("too large"));

        assertThat(failure.temporary()).isFalse();
    }

    @Test
    void aRetriableBrokerErrorIsTemporary() {
        assertThat(KafkaFailures.translate(new TimeoutException("slow")).temporary()).isTrue();
    }

    @Test
    void anyOtherErrorIsTemporary() {
        assertThat(KafkaFailures.translate(new IllegalStateException("closed")).temporary()).isTrue();
    }

    @Test
    void theCauseOfAnExecutionExceptionIsTheErrorThatIsSorted() {
        SinkFailure failure = KafkaFailures.translate(
                new ExecutionException(new RecordTooLargeException("too large")));

        assertThat(failure.temporary()).isFalse();
    }
}
