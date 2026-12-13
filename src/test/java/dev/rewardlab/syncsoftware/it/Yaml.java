package dev.rewardlab.syncsoftware.it;

import java.nio.file.Path;

/** The YAML text of a test configuration (SPEC section 3). Each route is one item of the routes list. */
final class Yaml {

    private Yaml() {
    }

    /** The whole document: the connection blocks, the statistics file and the routes. */
    static String document(Path statsFile, String... routes) {
        return """
            connections:
              kafka: { bootstrap: "127.0.0.1:19092" }
              nats: { url: "nats://127.0.0.1:4222" }
              postgres: { url: "jdbc:postgresql://127.0.0.1:55432/sync", user: sync, password: sync }
              couchbase: { connection: "couchbase://127.0.0.1", user: Administrator, password: password, bucket: sync }
            stats_file: "%s"
            routes:
            """.formatted(statsFile) + String.join("", routes);
    }

    /** One route. Its filter keeps the events of type order. The DLQ is left out when {@code dlq} is null. */
    static String route(String name, String from, String to, String dlq) {
        String route = "  - name: " + name + "\n    from: " + from + "\n    to: " + to
                + "\n    where: { \"$.type\": \"order\" }\n";
        return dlq == null ? route : route + "    dlq: " + dlq + "\n";
    }
}
