package dev.rewardlab.syncsoftware.json;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SumsTest {

    @Test
    void fitsAtTheLimitsOfThePositiveRange() {
        assertThat(Sums.fits(Long.MAX_VALUE, 0)).isTrue();
        assertThat(Sums.fits(Long.MAX_VALUE - 5, 5)).isTrue();
        assertThat(Sums.fits(Long.MAX_VALUE - 4, 5)).isFalse();
        assertThat(Sums.fits(Long.MAX_VALUE, 1)).isFalse();
    }

    @Test
    void fitsAtTheLimitsOfTheNegativeRange() {
        assertThat(Sums.fits(Long.MIN_VALUE, 0)).isTrue();
        assertThat(Sums.fits(Long.MIN_VALUE, -1)).isFalse();
        assertThat(Sums.fits(Long.MIN_VALUE + 5, -5)).isTrue();
        assertThat(Sums.fits(Long.MIN_VALUE + 5, -6)).isFalse();
    }

    @Test
    void fitsCrossingZeroWithoutOverflow() {
        assertThat(Sums.fits(Long.MIN_VALUE, Long.MAX_VALUE)).isTrue();
        assertThat(Sums.fits(-1, 1)).isTrue();
    }
}
