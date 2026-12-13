package dev.rewardlab.syncsoftware.spec;

import java.util.Arrays;
import java.util.Optional;

/** The four systems of SPEC section 2, with the key that the YAML file uses for each one. */
public enum SystemKind {
    KAFKA("kafka"),
    NATS("nats"),
    POSTGRES("postgres"),
    COUCHBASE("couchbase");

    private final String key;

    SystemKind(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static Optional<SystemKind> ofKey(String key) {
        return Arrays.stream(values()).filter(kind -> kind.key.equals(key)).findFirst();
    }
}
