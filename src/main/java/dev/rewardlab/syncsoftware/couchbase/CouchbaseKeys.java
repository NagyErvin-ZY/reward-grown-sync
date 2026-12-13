package dev.rewardlab.syncsoftware.couchbase;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The document ids of a feed and of the private state (SPEC sections 5, 6 and 10).
 * Each id is a pure function of its inputs.
 */
final class CouchbaseKeys {

    private CouchbaseKeys() {
    }

    /** The entry of a feed with the given number. */
    static String feedEntry(String feed, long number) {
        return feed + "::" + number;
    }

    /** The marker that records the feed entry of one event id. The hash keeps the id short. */
    static String feedMarker(String feed, String eventId) {
        return "sync::mark::" + feed + "::" + sha256Hex(eventId);
    }

    /** The last number that this route wrote to a feed. */
    static String feedHint(String feed) {
        return "sync::hint::" + feed;
    }

    /** The position of a route in a Couchbase feed source. */
    static String routeCursor(String route) {
        return "sync::cursor::" + route;
    }

    /** The state document of one key of an apply sink. */
    static String applyDocument(String prefix, String key) {
        return prefix + "::" + key;
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is not available", missing);
        }
    }
}
