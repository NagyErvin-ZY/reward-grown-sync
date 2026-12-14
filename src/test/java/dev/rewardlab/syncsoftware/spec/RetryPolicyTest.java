package dev.rewardlab.syncsoftware.spec;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    @Test
    void theDelayDoublesUntilTheMaximum() {
        RetryPolicy policy = RetryPolicy.DEFAULT;
        assertThat(policy.delayAfter(1)).isEqualTo(100);
        assertThat(policy.delayAfter(2)).isEqualTo(200);
        assertThat(policy.delayAfter(3)).isEqualTo(400);
        assertThat(policy.delayAfter(5)).isEqualTo(1600);
        assertThat(policy.delayAfter(6)).isEqualTo(2000);
        assertThat(policy.delayAfter(50)).isEqualTo(2000);
    }

    @Test
    void aMaximumEqualToTheBackoffKeepsTheDelayFixed() {
        RetryPolicy policy = new RetryPolicy(300, 300, 2);
        assertThat(policy.delayAfter(1)).isEqualTo(300);
        assertThat(policy.delayAfter(9)).isEqualTo(300);
    }

    @Test
    void theMaximumCapsADoublingThatWouldPassIt() {
        RetryPolicy policy = new RetryPolicy(100, 350, 2);
        assertThat(policy.delayAfter(2)).isEqualTo(200);
        assertThat(policy.delayAfter(3)).isEqualTo(350);
    }

    @Test
    void aDelayAtTheLargestValueStaysThereWithoutOverflow() {
        RetryPolicy policy = new RetryPolicy(Long.MAX_VALUE, Long.MAX_VALUE, 2);
        assertThat(policy.delayAfter(2)).isEqualTo(Long.MAX_VALUE);
    }
}
