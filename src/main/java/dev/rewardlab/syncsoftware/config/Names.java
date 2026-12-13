package dev.rewardlab.syncsoftware.config;

import java.util.regex.Pattern;

/** The name rules of SPEC section 3 (error 7). */
final class Names {

    static final Pattern ROUTE = Pattern.compile("[a-z][a-z0-9_]{0,39}");
    static final Pattern KAFKA_TOPIC = Pattern.compile("[A-Za-z0-9._-]{1,200}");
    static final Pattern NATS_STREAM = Pattern.compile("[A-Za-z0-9_-]{1,60}");
    static final Pattern NATS_SUBJECT = Pattern.compile("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*");
    static final Pattern POSTGRES_TABLE = Pattern.compile("[a-z_][a-z0-9_]{0,62}");
    static final Pattern COUCHBASE_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,100}");

    private Names() {
    }

    static String checked(String value, Pattern pattern, String where) {
        if (!pattern.matcher(value).matches()) {
            throw new ConfigException(where + ": not a valid name: " + value);
        }
        return value;
    }
}
