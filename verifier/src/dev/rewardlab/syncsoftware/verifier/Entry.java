package dev.rewardlab.syncsoftware.verifier;

/** One entry of an append sink, in sink order. body = JSON text as stored. */
public record Entry(String id, String key, String body) {}
