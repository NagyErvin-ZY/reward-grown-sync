package dev.rewardlab.syncsoftware.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class SinkFailureTest {

    @Test
    void aFailureWithoutACauseSaysThatThereIsNoCause() {
        SinkFailure temporary = SinkFailure.temporary(null);
        SinkFailure permanent = SinkFailure.permanent(null);

        assertThat(temporary.getMessage()).isEqualTo("no cause");
        assertThat(temporary.getCause()).isNull();
        assertThat(temporary.temporary()).isTrue();
        assertThat(permanent.getMessage()).isEqualTo("no cause");
        assertThat(permanent.temporary()).isFalse();
    }

    @Test
    void aFailureKeepsItsCauseAndNamesItInTheMessage() {
        IOException cause = new IOException("disk full");

        SinkFailure failure = SinkFailure.permanent(cause);

        assertThat(failure.getCause()).isSameAs(cause);
        assertThat(failure.getMessage()).isEqualTo("java.io.IOException: disk full");
        assertThat(failure.temporary()).isFalse();
    }
}
