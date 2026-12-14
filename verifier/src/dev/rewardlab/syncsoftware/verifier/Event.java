package dev.rewardlab.syncsoftware.verifier;

/** One source event. body is the payload text. id may be null for kafka/nats (= no id header). */
public record Event(String id, String key, String body) {}
