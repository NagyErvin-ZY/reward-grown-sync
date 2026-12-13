package dev.rewardlab.syncsoftware.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import dev.rewardlab.syncsoftware.engine.Incoming;
import org.junit.jupiter.api.Test;

class DeadLetterTest {

    @Test
    void buildsTheIdAndTheBodyFromTheItem() {
        Incoming item = new Incoming("a1", "k1", "{\"a\":1}", "p0", 7, true);

        var dead = DeadLetter.of("r", item, "value", "k9");

        assertThat(dead.id()).isEqualTo("dlq:r:a1");
        assertThat(dead.key()).isEqualTo("k9");
        assertThat(dead.lane()).isEqualTo("p0");
        assertThat(dead.position()).isEqualTo(7);
        assertThat(dead.delta()).isZero();
        assertThat(dead.body().get("error").asText()).isEqualTo("value");
        assertThat(dead.body().get("route").asText()).isEqualTo("r");
        assertThat(dead.body().get("id").asText()).isEqualTo("a1");
        assertThat(dead.body().get("payload").asText()).isEqualTo("{\"a\":1}");
    }

    @Test
    void aNullPayloadBecomesAnEmptyText() {
        Incoming item = new Incoming("a1", "k1", null, "p0", 7, false);

        assertThat(DeadLetter.of("r", item, "parse", "k1").body().get("payload").asText()).isEmpty();
    }

    @Test
    void stepsDescribeTheirOutcome() {
        var event = DeadLetter.of("r", new Incoming("a1", "k1", "{}", "p0", 7, true), "parse", "k1");

        assertThat(Step.ready(event).isFiltered()).isFalse();
        assertThat(Step.ready(event).isFailed()).isFalse();
        assertThat(Step.failed("key", "k1").isFailed()).isTrue();
        assertThat(Step.failed("key", "k1").isFiltered()).isFalse();
        assertThat(Step.filtered().isFiltered()).isTrue();
        assertThat(Step.filtered().isFailed()).isFalse();
    }
}
