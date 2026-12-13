package dev.rewardlab.syncsoftware.spec;

/**
 * The retry values of a route (SPEC section 1, route key {@code retry}).
 *
 * @param backoffMs the delay after the first failed attempt
 * @param maxBackoffMs the largest delay; the delay doubles until it reaches this value
 * @param maxAttempts the number of attempts for an error that is not temporary
 */
public record RetryPolicy(long backoffMs, long maxBackoffMs, int maxAttempts) {

    public static final RetryPolicy DEFAULT = new RetryPolicy(100, 2000, 5);

    /** The delay after the given number of failed attempts: the backoff, then twice that, up to the maximum. */
    public long delayAfter(int failedAttempts) {
        long delay = backoffMs;
        for (int doubling = 1; doubling < failedAttempts && delay < maxBackoffMs; doubling++) {
            delay = Math.min(maxBackoffMs, delay * 2);
        }
        return delay;
    }
}
