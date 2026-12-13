package dev.rewardlab.syncsoftware.json;

/** Integer arithmetic for the apply sinks: a sum must stay in the range of a 64-bit signed integer. */
public final class Sums {

    private Sums() {
    }

    /** True when current plus delta is still a 64-bit signed integer. */
    public static boolean fits(long current, long delta) {
        return delta >= 0 ? current <= Long.MAX_VALUE - delta : current >= Long.MIN_VALUE - delta;
    }
}
