package dev.rewardlab.syncsoftware.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.rewardlab.syncsoftware.spec.Config;
import dev.rewardlab.syncsoftware.spec.Connections;
import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;
import dev.rewardlab.syncsoftware.spec.SourceSpec;
import dev.rewardlab.syncsoftware.spec.SystemKind;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Builds a Config from the YAML tree and checks the rules of SPEC section 3 that cross several keys. */
public final class ConfigParser {

    private static final Set<String> TOP_KEYS = Set.of("connections", "stats_file", "routes");
    private static final String TOP = "the top level";
    private static final String CONNECTIONS = "connections";

    private ConfigParser() {
    }

    /** Checks a parsed YAML tree. Throws ConfigException with a message that names the broken key. */
    public static Config parse(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new ConfigException(TOP + " must be a mapping");
        }
        ObjectNode top = (ObjectNode) root;
        Fields.onlyKeys(top, TOP, TOP_KEYS);
        Connections connections = parseConnections(Fields.optionalObject(top, TOP, CONNECTIONS));
        String statsFile = Fields.optional(top, TOP, "stats_file");
        List<RouteSpec> routes = RouteParser.parseAll(top.get("routes"));
        routes.forEach(route -> requireConnections(connections, route));
        return new Config(statsFile == null ? null : Path.of(statsFile), connections, routes);
    }

    /** Reads the {@code connections} block (SPEC section 3, errors 2, 3 and 11). */
    private static Connections parseConnections(ObjectNode node) {
        if (node == null) {
            return new Connections(null, null, null, null);
        }
        Fields.onlyKeys(node, CONNECTIONS, Set.of("kafka", "nats", "postgres", "couchbase"));
        return new Connections(kafka(node), nats(node), postgres(node), couchbase(node));
    }

    private static Connections.Kafka kafka(ObjectNode node) {
        ObjectNode block = block(node, "kafka", "bootstrap");
        return block == null ? null : new Connections.Kafka(Fields.required(block, at("kafka"), "bootstrap"));
    }

    private static Connections.Nats nats(ObjectNode node) {
        ObjectNode block = block(node, "nats", "url");
        return block == null ? null : new Connections.Nats(Fields.required(block, at("nats"), "url"));
    }

    private static Connections.Postgres postgres(ObjectNode node) {
        ObjectNode block = block(node, "postgres", "url", "user", "password");
        if (block == null) {
            return null;
        }
        return new Connections.Postgres(Fields.required(block, at("postgres"), "url"),
                Fields.required(block, at("postgres"), "user"), Fields.required(block, at("postgres"), "password"));
    }

    private static Connections.Couchbase couchbase(ObjectNode node) {
        ObjectNode block = block(node, "couchbase", "connection", "user", "password", "bucket");
        if (block == null) {
            return null;
        }
        return new Connections.Couchbase(Fields.required(block, at("couchbase"), "connection"),
                Fields.required(block, at("couchbase"), "user"), Fields.required(block, at("couchbase"), "password"),
                Fields.required(block, at("couchbase"), "bucket"));
    }

    /** The block of one system with its allowed keys, or null when the block is absent. */
    private static ObjectNode block(ObjectNode node, String system, String... keys) {
        ObjectNode block = Fields.optionalObject(node, CONNECTIONS, system);
        if (block != null) {
            Fields.onlyKeys(block, at(system), Set.of(keys));
        }
        return block;
    }

    private static String at(String system) {
        return CONNECTIONS + "." + system;
    }

    private static void requireConnections(Connections connections, RouteSpec route) {
        SourceSpec from = route.from();
        requireConfigured(connections, from.system(), route.name());
        requireConfigured(connections, route.to().system(), route.name());
        if (route.dlq() != null) {
            requireConfigured(connections, route.dlq().system(), route.name());
        }
    }

    private static void requireConfigured(Connections connections, SystemKind system, String route) {
        boolean configured = switch (system) {
            case KAFKA -> connections.kafka() != null;
            case NATS -> connections.nats() != null;
            case POSTGRES -> connections.postgres() != null;
            case COUCHBASE -> connections.couchbase() != null;
        };
        if (!configured) {
            throw new ConfigException("route " + route + " uses " + system.key() + ", which has no connection block");
        }
    }

    /** Used by RouteParser: true when a source and a sink are the same place. */
    static boolean sameTarget(SystemKind left, String leftName, SystemKind right, String rightName) {
        return left == right && leftName.equals(rightName);
    }

    static boolean sameTarget(SourceSpec source, SinkSpec sink) {
        return sameTarget(source.system(), source.name(), sink.system(), sink.name());
    }
}
