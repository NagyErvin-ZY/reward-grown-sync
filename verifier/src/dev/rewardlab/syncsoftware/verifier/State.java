package dev.rewardlab.syncsoftware.verifier;

/**
 * One state of an apply sink. Postgres: extra is empty, expiry null. Couchbase: last = JSON text of
 * the "last" field, extra = all other top-level fields except last/count/sum, expiry = document expiry or null.
 */
public record State(String last, long count, long sum, java.util.Map<String, Object> extra, java.time.Instant expiry) {}
