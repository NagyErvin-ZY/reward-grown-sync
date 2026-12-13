package dev.rewardlab.syncsoftware.config;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.json.PathExpr;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import dev.rewardlab.syncsoftware.spec.SystemKind;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/** Reads the {@code from}, {@code to} and {@code dlq} keys (SPEC section 3, forms of sources and sinks). */
final class EndpointParser {

    private static final long DEFAULT_ACK_WAIT_MS = 30000;

    private EndpointParser() {
    }

    static SourceSpec source(ObjectNode node, String where) {
        SystemKind system = onlySystem(node, where);
        ObjectNode body = Fields.requiredObject(node, where, system.key());
        String at = where + "." + system.key();
        return switch (system) {
            case KAFKA -> kafkaSource(body, at);
            case NATS -> natsSource(body, at);
            case POSTGRES -> postgresSource(body, at);
            case COUCHBASE -> couchbaseSource(body, at);
        };
    }

    static SinkSpec sink(ObjectNode node, String where) {
        SystemKind system = onlySystem(node, where);
        ObjectNode body = Fields.requiredObject(node, where, system.key());
        String at = where + "." + system.key();
        return switch (system) {
            case KAFKA -> kafkaSink(body, at);
            case NATS -> natsSink(body, at);
            case POSTGRES -> postgresSink(body, at);
            case COUCHBASE -> couchbaseSink(body, at);
        };
    }

    private static SystemKind onlySystem(ObjectNode node, String where) {
        List<SystemKind> systems = new ArrayList<>();
        for (Iterator<String> keys = node.fieldNames(); keys.hasNext(); ) {
            String key = keys.next();
            systems.add(SystemKind.ofKey(key).orElseThrow(
                    () -> new ConfigException(where + ": the key " + key + " is not a system")));
        }
        if (systems.size() != 1) {
            throw new ConfigException(where + " must name exactly one system");
        }
        return systems.get(0);
    }

    private static SourceSpec kafkaSource(ObjectNode body, String where) {
        Fields.onlyKeys(body, where, Set.of("topic"));
        String topic = Names.checked(Fields.required(body, where, "topic"), Names.KAFKA_TOPIC, where + ".topic");
        return new SourceSpec(SystemKind.KAFKA, topic, null, 0);
    }

    private static SourceSpec natsSource(ObjectNode body, String where) {
        Fields.onlyKeys(body, where, Set.of("stream", "subject", "ack_wait_ms"));
        String stream = Names.checked(Fields.required(body, where, "stream"), Names.NATS_STREAM, where + ".stream");
        String subject = natsSubject(body, where);
        long ackWait = Fields.positiveIntOr(body, where, "ack_wait_ms", DEFAULT_ACK_WAIT_MS);
        return new SourceSpec(SystemKind.NATS, subject, stream, ackWait);
    }

    private static SourceSpec postgresSource(ObjectNode body, String where) {
        Fields.onlyKeys(body, where, Set.of("table"));
        return new SourceSpec(SystemKind.POSTGRES, postgresTable(body, where), null, 0);
    }

    private static SourceSpec couchbaseSource(ObjectNode body, String where) {
        Fields.onlyKeys(body, where, Set.of("feed"));
        return new SourceSpec(SystemKind.COUCHBASE, couchbaseName(body, "feed", where), null, 0);
    }

    private static SinkSpec kafkaSink(ObjectNode body, String where) {
        Fields.onlyKeys(body, where, Set.of("topic"));
        String topic = Names.checked(Fields.required(body, where, "topic"), Names.KAFKA_TOPIC, where + ".topic");
        return new SinkSpec(SystemKind.KAFKA, topic, false, null);
    }

    private static SinkSpec natsSink(ObjectNode body, String where) {
        Fields.onlyKeys(body, where, Set.of("subject"));
        return new SinkSpec(SystemKind.NATS, natsSubject(body, where), false, null);
    }

    private static SinkSpec postgresSink(ObjectNode body, String where) {
        Fields.onlyKeys(body, where, Set.of("table", "mode", "sum"));
        boolean apply = applyMode(body, where);
        String table = postgresTable(body, where);
        return new SinkSpec(SystemKind.POSTGRES, table, apply, sumPath(body, apply, where));
    }

    private static SinkSpec couchbaseSink(ObjectNode body, String where) {
        Fields.onlyKeys(body, where, Set.of("feed", "prefix", "mode", "sum"));
        boolean apply = applyMode(body, where);
        boolean feedGiven = body.has("feed");
        boolean prefixGiven = body.has("prefix");
        if (feedGiven == prefixGiven) {
            throw new ConfigException(where + " must have exactly one of feed and prefix");
        }
        if (feedGiven == apply) {
            throw new ConfigException(where + ": a feed is an append sink and a prefix is an apply sink");
        }
        String name = couchbaseName(body, feedGiven ? "feed" : "prefix", where);
        return new SinkSpec(SystemKind.COUCHBASE, name, apply, sumPath(body, apply, where));
    }

    private static boolean applyMode(ObjectNode body, String where) {
        String mode = Fields.required(body, where, "mode");
        return switch (mode) {
            case "append" -> false;
            case "apply" -> true;
            default -> throw new ConfigException(where + ".mode must be append or apply");
        };
    }

    private static PathExpr sumPath(ObjectNode body, boolean apply, String where) {
        String text = Fields.optional(body, where, "sum");
        if (text == null) {
            return null;
        }
        if (!apply) {
            throw new ConfigException(where + ": sum needs mode apply");
        }
        return StepParser.path(text, where + ".sum");
    }

    private static String natsSubject(ObjectNode body, String where) {
        return Names.checked(Fields.required(body, where, "subject"), Names.NATS_SUBJECT, where + ".subject");
    }

    private static String postgresTable(ObjectNode body, String where) {
        return Names.checked(Fields.required(body, where, "table"), Names.POSTGRES_TABLE, where + ".table");
    }

    private static String couchbaseName(ObjectNode body, String key, String where) {
        return Names.checked(Fields.required(body, where, key), Names.COUCHBASE_NAME, where + "." + key);
    }
}
