package dev.rewardlab.syncsoftware.engine;

/** What a sink did with one event. */
public enum Outcome {
    /** The effect is in the sink now. */
    STORED,
    /** The effect was in the sink already. */
    PRESENT,
    /** An apply sink refused the value: the sum would not fit in 64 bits. The state did not change. */
    VALUE_REJECTED
}
