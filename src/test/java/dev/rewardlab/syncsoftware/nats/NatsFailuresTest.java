package dev.rewardlab.syncsoftware.nats;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class NatsFailuresTest {

    @Test
    void anArgumentThatTheClientRefusesIsPermanent() {
        assertThat(NatsFailures.translate(new IllegalArgumentException("bad subject")).temporary()).isFalse();
    }

    @Test
    void aConnectionFailureIsTemporary() {
        assertThat(NatsFailures.translate(new IOException("connection reset")).temporary()).isTrue();
    }
}
