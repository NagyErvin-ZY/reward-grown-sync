package dev.rewardlab.syncsoftware.verifier;

import com.couchbase.client.core.error.DocumentExistsException;
import com.couchbase.client.core.error.DocumentNotFoundException;
import com.couchbase.client.java.Bucket;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.ClusterOptions;
import com.couchbase.client.java.Collection;
import com.couchbase.client.java.codec.RawJsonTranscoder;
import com.couchbase.client.java.kv.GetOptions;
import com.couchbase.client.java.kv.GetResult;
import com.couchbase.client.java.kv.InsertOptions;
import com.couchbase.client.java.kv.ScanOptions;
import com.couchbase.client.java.kv.ScanResult;
import com.couchbase.client.java.kv.ScanType;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamManagement;
import io.nats.client.JetStreamOptions;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.api.MessageInfo;
import io.nats.client.api.StorageType;
import io.nats.client.api.StreamConfiguration;
import io.nats.client.api.StreamInfo;
import io.nats.client.impl.Headers;
import io.nats.client.impl.NatsMessage;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.RetriableException;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Server helpers for the hidden verifier. Talks to the real servers of SPEC section 2. */
public final class Lab implements AutoCloseable {

    static final String KAFKA_BOOTSTRAP = "127.0.0.1:19092";
    static final String NATS_URL = "nats://127.0.0.1:4222";
    static final String PG_URL = "jdbc:postgresql://127.0.0.1:55432/sync";
    static final String PG_USER = "sync";
    static final String PG_PASSWORD = "sync";
    static final String CB_CONNECTION = "couchbase://127.0.0.1";
    static final String CB_USER = "Administrator";
    static final String CB_PASSWORD = "password";
    static final String CB_BUCKET = "sync";

    static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .build();

    private static final Pattern RUN_ID = Pattern.compile("[a-z0-9]{4,10}");
    private static final Pattern NAME = Pattern.compile("[a-z0-9_]{1,24}");
    private static final int CB_BATCH = 64;

    private final String runId;
    private final Set<String> names = ConcurrentHashMap.newKeySet();
    private final Queue<String> topics = new ConcurrentLinkedQueue<>();
    private final Queue<String> streams = new ConcurrentLinkedQueue<>();
    private final Queue<String> tables = new ConcurrentLinkedQueue<>();
    private final Queue<String> feeds = new ConcurrentLinkedQueue<>();
    private final Queue<String> prefixes = new ConcurrentLinkedQueue<>();
    private final Queue<AutoCloseable> closeables = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    private Admin admin;
    private KafkaProducer<String, String> producer;
    private Connection nats;
    private JetStreamManagement jsm;
    private JetStream js;
    private Cluster cluster;
    private Collection collection;

    public Lab(String runId) {
        if (runId == null || !RUN_ID.matcher(runId).matches()) {
            throw new IllegalArgumentException("runId must match [a-z0-9]{4,10}: " + runId);
        }
        this.runId = runId;
        try {
            Properties ap = new Properties();
            ap.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA_BOOTSTRAP);
            ap.put(AdminClientConfig.CLIENT_ID_CONFIG, "verifier-admin-" + runId);
            ap.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, "15000");
            ap.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, "30000");
            admin = Admin.create(ap);

            Properties pp = new Properties();
            pp.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA_BOOTSTRAP);
            pp.put(ProducerConfig.CLIENT_ID_CONFIG, "verifier-producer-" + runId);
            pp.put(ProducerConfig.ACKS_CONFIG, "all");
            pp.put(ProducerConfig.LINGER_MS_CONFIG, "0");
            pp.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "10000");
            pp.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "30000");
            pp.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, "15000");
            pp.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
            pp.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
            producer = new KafkaProducer<>(pp);

            nats = Nats.connect(Options.builder().server(NATS_URL).maxReconnects(-1)
                    .connectionTimeout(Duration.ofSeconds(5)).build());
            JetStreamOptions jo = JetStreamOptions.builder().requestTimeout(Duration.ofSeconds(10)).build();
            jsm = nats.jetStreamManagement(jo);
            js = nats.jetStream(jo);

            cluster = Cluster.connect(CB_CONNECTION, ClusterOptions.clusterOptions(CB_USER, CB_PASSWORD));
            Bucket bucket = cluster.bucket(CB_BUCKET);
            bucket.waitUntilReady(Duration.ofSeconds(30));
            collection = bucket.defaultCollection();
        } catch (Exception e) {
            close();
            throw new IllegalStateException("Lab could not open the clients: " + e, e);
        }
    }

    public String runId() { return runId; }

    public String connectionsYaml() {
        return "connections:\n"
                + "  kafka:     { bootstrap: \"" + KAFKA_BOOTSTRAP + "\" }\n"
                + "  nats:      { url: \"" + NATS_URL + "\" }\n"
                + "  postgres:  { url: \"" + PG_URL + "\", user: " + PG_USER + ", password: " + PG_PASSWORD + " }\n"
                + "  couchbase: { connection: \"" + CB_CONNECTION + "\", user: " + CB_USER + ", password: "
                + CB_PASSWORD + ", bucket: " + CB_BUCKET + " }\n";
    }

    // ------------------------------------------------------------------ factories

    public Source source(String system, String name) throws Exception {
        switch (system) {
            case "kafka": return kafkaSource(name, 1);
            case "nats": {
                claim(name);
                String stream = natsStream(name), subject = natsSubject(name);
                createStream(stream, subject, 0);
                return new NatsSource(stream, subject);
            }
            case "postgres": {
                claim(name);
                String table = lower(name);
                createTable(outboxDdl(table, 0), table);
                return new PgSource(table);
            }
            case "couchbase": {
                claim(name);
                String feed = lower(name);
                feeds.add(feed);
                return new CbSource(feed);
            }
            default: throw new IllegalArgumentException("unknown source system: " + system);
        }
    }

    public Source kafkaSource(String name, int partitions) throws Exception {
        if (partitions < 1) throw new IllegalArgumentException("partitions < 1");
        claim(name);
        String topic = lower(name);
        createTopic(topic, partitions, Map.of());
        return new KafkaSource(topic, partitions);
    }

    public Sink sink(String kind, String name, int limit) throws Exception {
        if (limit < 0) throw new IllegalArgumentException("limit < 0");
        switch (kind) {
            case "kafka": {
                claim(name);
                String topic = lower(name);
                createTopic(topic, 1, limit > 0 ? Map.of("max.message.bytes", Integer.toString(limit)) : Map.of());
                return new KafkaSink(topic);
            }
            case "nats": {
                claim(name);
                String stream = natsStream(name), subject = natsSubject(name);
                createStream(stream, subject, limit);
                return new NatsSink(stream, subject);
            }
            case "postgres.append": {
                claim(name);
                String table = lower(name);
                createTable(outboxDdl(table, limit), table);
                return new PgAppendSink(table);
            }
            case "postgres.apply": {
                claim(name);
                String table = lower(name);
                createTable("create table " + table + " (key text primary key, last text not null"
                        + (limit > 0 ? " check (char_length(last) <= " + limit + ")" : "")
                        + ", count bigint not null, sum bigint not null)", table);
                return new PgApplySink(table);
            }
            case "couchbase.append": {
                claim(name);
                String feed = lower(name);
                feeds.add(feed);
                return new CbAppendSink(feed);
            }
            case "couchbase.apply": {
                claim(name);
                String prefix = lower(name);
                prefixes.add(prefix);
                return new CbApplySink(prefix);
            }
            default: throw new IllegalArgumentException("unknown sink kind: " + kind);
        }
    }

    public String natsSubjectWithoutStream(String name) {
        if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("bad name: " + name);
        return "v." + runId + ".nostream." + name;
    }

    public Collection couchbase() { return collection; }

    public java.sql.Connection postgres() throws Exception {
        Properties p = new Properties();
        p.setProperty("user", PG_USER);
        p.setProperty("password", PG_PASSWORD);
        p.setProperty("connectTimeout", "10");
        p.setProperty("ApplicationName", "verifier-" + runId);
        java.sql.Connection c = DriverManager.getConnection(PG_URL, p);
        c.setAutoCommit(true);
        return c;
    }

    // ------------------------------------------------------------------ names

    private void claim(String name) {
        if (closed.get()) throw new IllegalStateException("Lab is closed");
        if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("bad name: " + name);
        if (!names.add(name)) throw new IllegalArgumentException("name used already in this Lab: " + name);
    }

    private String lower(String name) { return "v_" + runId + "_" + name; }
    private String natsStream(String name) { return "V_" + runId + "_" + name; }
    private String natsSubject(String name) { return "v." + runId + "." + name; }

    // ------------------------------------------------------------------ kafka admin

    private static Throwable unwrap(Throwable t) {
        while ((t instanceof ExecutionException || t instanceof CompletionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    private static boolean transientKafka(Throwable t) {
        return t instanceof RetriableException || t instanceof org.apache.kafka.common.errors.TimeoutException
                || t instanceof java.util.concurrent.TimeoutException;
    }

    private void createTopic(String topic, int partitions, Map<String, String> configs) throws Exception {
        topics.add(topic);
        long backoff = 200;
        for (int attempt = 1; ; attempt++) {
            try {
                admin.createTopics(List.of(new NewTopic(topic, partitions, (short) 1).configs(configs)))
                        .all().get(30, java.util.concurrent.TimeUnit.SECONDS);
                break;
            } catch (Exception e) {
                Throwable c = unwrap(e);
                if (c instanceof TopicExistsException && attempt > 1) break;   // our earlier attempt made it
                if (!transientKafka(c) || attempt >= 10) throw new IllegalStateException("createTopic " + topic + ": " + c, c);
                Thread.sleep(backoff);
                backoff = Math.min(backoff * 2, 2000);
            }
        }
        // wait until the metadata shows all partitions with a leader
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (true) {
            try {
                TopicDescription d = admin.describeTopics(List.of(topic)).allTopicNames()
                        .get(10, java.util.concurrent.TimeUnit.SECONDS).get(topic);
                if (d != null && d.partitions().size() == partitions
                        && d.partitions().stream().allMatch(p -> p.leader() != null && !p.leader().isEmpty())) {
                    return;
                }
            } catch (Exception e) {
                Throwable c = unwrap(e);
                if (!(c instanceof UnknownTopicOrPartitionException) && !transientKafka(c)) {
                    throw new IllegalStateException("describeTopic " + topic + ": " + c, c);
                }
            }
            if (System.nanoTime() > deadline) throw new IllegalStateException("topic not ready: " + topic);
            Thread.sleep(100);
        }
    }

    // ------------------------------------------------------------------ nats admin

    private void createStream(String stream, String subject, int limit) throws Exception {
        streams.add(stream);
        StreamConfiguration.Builder b = StreamConfiguration.builder().name(stream).subjects(subject)
                .storageType(StorageType.Memory).duplicateWindow(Duration.ofMinutes(2));
        if (limit > 0) b.maximumMessageSize(limit);
        StreamConfiguration sc = b.build();
        long backoff = 200;
        for (int attempt = 1; ; attempt++) {
            try {
                jsm.addStream(sc);
                return;
            } catch (java.io.IOException e) {
                if (attempt >= 8) throw e;
            } catch (JetStreamApiException e) {
                // 10058 = stream name already in use: accept only if our own earlier attempt made it
                if (attempt > 1 && e.getApiErrorCode() == 10058) return;
                throw e;
            }
            Thread.sleep(backoff);
            backoff = Math.min(backoff * 2, 2000);
        }
    }

    // ------------------------------------------------------------------ postgres admin

    private static String outboxDdl(String table, int limit) {
        return "create table " + table + " (seq bigint generated always as identity primary key,"
                + " id text not null unique, key text not null, body text not null"
                + (limit > 0 ? " check (char_length(body) <= " + limit + ")" : "") + ")";
    }

    private void createTable(String ddl, String table) throws Exception {
        tables.add(table);
        try (java.sql.Connection c = postgres(); Statement s = c.createStatement()) {
            s.execute(ddl);
        }
    }

    /** A cached connection, guarded by its own lock, that reopens itself after a failure. */
    private final class PgConn implements AutoCloseable {
        private java.sql.Connection conn;

        PgConn() { closeables.add(this); }

        synchronized <T> T with(SqlWork<T> work) throws Exception {
            for (int attempt = 1; ; attempt++) {
                try {
                    if (conn == null || conn.isClosed()) conn = postgres();
                    return work.run(conn);
                } catch (java.sql.SQLException e) {
                    boolean broken = conn == null || !safeValid(conn);
                    if (!broken || attempt >= 2) throw e;
                    try { conn.close(); } catch (Exception ignore) { }
                    conn = null;
                }
            }
        }

        private boolean safeValid(java.sql.Connection c) {
            try { return c.isValid(2); } catch (Exception e) { return false; }
        }

        @Override public synchronized void close() {
            if (conn != null) { try { conn.close(); } catch (Exception ignore) { } conn = null; }
        }
    }

    @FunctionalInterface private interface SqlWork<T> { T run(java.sql.Connection c) throws Exception; }

    // ------------------------------------------------------------------ helpers

    static String yamlQuote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            if (ch == '"' || ch == '\\') b.append('\\').append(ch);
            else if (ch < 0x20) b.append(String.format("\\x%02x", (int) ch));
            else b.append(ch);
        }
        return b.append('"').toString();
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v != null && v.isTextual() ? v.asText() : null;
    }

    private static String jsonText(JsonNode n) {
        try { return n == null ? null : JSON.writeValueAsString(n); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static boolean isNotFound(Throwable t) { return unwrap(t) instanceof DocumentNotFoundException; }

    /** Reads <feed>::1, ::2, ... until the first missing number, in batches. Returns the raw contents in order. */
    private List<byte[]> readFeed(String feed) throws Exception {
        List<byte[]> out = new ArrayList<>();
        GetOptions go = GetOptions.getOptions().transcoder(RawJsonTranscoder.INSTANCE);
        for (long base = 1; ; base += CB_BATCH) {
            List<CompletableFuture<GetResult>> fs = new ArrayList<>(CB_BATCH);
            for (int i = 0; i < CB_BATCH; i++) fs.add(collection.async().get(feed + "::" + (base + i), go));
            for (CompletableFuture<GetResult> f : fs) {
                try {
                    out.add(f.join().contentAsBytes());
                } catch (CompletionException e) {
                    if (isNotFound(e)) return out;
                    throw e;
                }
            }
        }
    }

    // ------------------------------------------------------------------ sources

    private final class KafkaSource implements Source {
        private final String topic;
        private final int partitions;
        KafkaSource(String topic, int partitions) { this.topic = topic; this.partitions = partitions; }
        public String system() { return "kafka"; }
        public String place() { return topic; }
        public String yaml(int ackWaitMs) { return "{ kafka: { topic: " + topic + " } }"; }
        public void emit(List<Event> events) throws Exception { emit(0, events); }
        public void emit(int partition, List<Event> events) throws Exception {
            if (partition < 0 || partition >= partitions) throw new IllegalArgumentException("partition " + partition);
            for (Event e : events) {
                List<Header> hs = e.id() == null ? List.of()
                        : List.of(new RecordHeader("sync-id", e.id().getBytes(StandardCharsets.UTF_8)));
                try {
                    producer.send(new ProducerRecord<>(topic, partition, e.key(), e.body(), hs)).get();
                } catch (ExecutionException x) {
                    Throwable c = unwrap(x);
                    if (c instanceof Exception) throw (Exception) c;
                    throw x;
                }
            }
        }
    }

    private final class NatsSource implements Source {
        private final String stream, subject;
        NatsSource(String stream, String subject) { this.stream = stream; this.subject = subject; }
        public String system() { return "nats"; }
        public String place() { return subject; }
        public String yaml(int ackWaitMs) {
            return "{ nats: { stream: " + stream + ", subject: " + subject
                    + (ackWaitMs > 0 ? ", ack_wait_ms: " + ackWaitMs : "") + " } }";
        }
        public void emit(List<Event> events) throws Exception {
            for (Event e : events) natsPublish(subject, e);
        }
        public void emit(int partition, List<Event> events) throws Exception { emit(events); }
    }

    void natsPublish(String subject, Event e) throws Exception {
        Headers h = new Headers();
        if (e.id() != null) h.add("Nats-Msg-Id", e.id());
        if (e.key() != null) h.add("Sync-Key", e.key());
        byte[] data = e.body() == null ? new byte[0] : e.body().getBytes(StandardCharsets.UTF_8);
        js.publish(NatsMessage.builder().subject(subject).headers(h).data(data).build());
    }

    private final class PgSource implements Source {
        private final String table;
        private final PgConn pg = new PgConn();
        PgSource(String table) { this.table = table; }
        public String system() { return "postgres"; }
        public String place() { return table; }
        public String yaml(int ackWaitMs) { return "{ postgres: { table: " + table + " } }"; }
        public void emit(List<Event> events) throws Exception {
            for (Event e : events) if (e.id() == null) throw new IllegalArgumentException("postgres event without id");
            pg.with(c -> {
                try (PreparedStatement ps = c.prepareStatement("insert into " + table + " (id, key, body) values (?, ?, ?)")) {
                    for (Event e : events) {
                        ps.setString(1, e.id());
                        ps.setString(2, e.key());
                        ps.setString(3, e.body());
                        ps.executeUpdate();
                    }
                }
                return null;
            });
        }
        public void emit(int partition, List<Event> events) throws Exception { emit(events); }
    }

    private final class CbSource implements Source {
        private final String feed;
        private long last;   // guarded by this
        CbSource(String feed) { this.feed = feed; }
        public String system() { return "couchbase"; }
        public String place() { return feed; }
        public String yaml(int ackWaitMs) { return "{ couchbase: { feed: " + feed + " } }"; }
        public synchronized void emit(List<Event> events) throws Exception {
            InsertOptions io = InsertOptions.insertOptions().transcoder(RawJsonTranscoder.INSTANCE);
            for (Event e : events) {
                ObjectNode doc = JSON.createObjectNode();
                if (e.id() != null) doc.put("id", e.id());
                if (e.key() != null) doc.put("key", e.key());
                JsonNode body = null;
                if (e.body() != null) {
                    try { body = JSON.readTree(e.body()); } catch (Exception ignore) { body = null; }
                }
                if (body != null && body.isObject()) doc.set("body", body);
                else if (e.body() == null) doc.putNull("body");
                else doc.put("body", e.body());
                String content = JSON.writeValueAsString(doc);
                long n = last + 1;
                while (true) {
                    try {
                        collection.insert(feed + "::" + n, content, io);
                        last = n;
                        break;
                    } catch (DocumentExistsException x) {
                        n++;
                    }
                }
            }
        }
        public void emit(int partition, List<Event> events) throws Exception { emit(events); }
    }

    // ------------------------------------------------------------------ sinks

    private abstract static class AppendSink implements Sink {
        public boolean append() { return true; }
        public Map<String, State> states() { throw new UnsupportedOperationException(kind() + " is an append sink"); }
    }

    private abstract static class ApplySink implements Sink {
        public boolean append() { return false; }
        public List<Entry> entries() { throw new UnsupportedOperationException(kind() + " is an apply sink"); }
    }

    private final class KafkaSink extends AppendSink {
        private final String topic;
        private final TopicPartition tp;
        private KafkaConsumer<String, String> consumer;   // guarded by this
        KafkaSink(String topic) { this.topic = topic; this.tp = new TopicPartition(topic, 0); }
        public String kind() { return "kafka"; }
        public String place() { return topic; }
        public String yaml(String sumPath) { return "{ kafka: { topic: " + topic + " } }"; }
        public synchronized List<Entry> entries() throws Exception {
            if (consumer == null) {
                Properties p = new Properties();
                p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA_BOOTSTRAP);
                p.put(ConsumerConfig.CLIENT_ID_CONFIG, "verifier-reader-" + topic);
                p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
                p.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
                p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "10000");
                p.put(ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG, "20");   // else a seek waits up to 500 ms for the idle fetch at the end
                p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
                p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
                consumer = new KafkaConsumer<>(p);
                consumer.assign(List.of(tp));
                KafkaConsumer<String, String> c = consumer;
                closeables.add(() -> { synchronized (KafkaSink.this) { c.close(org.apache.kafka.clients.consumer.CloseOptions.timeout(Duration.ofSeconds(2))); } });
            }
            consumer.seekToBeginning(List.of(tp));
            long end = consumer.endOffsets(List.of(tp), Duration.ofSeconds(10)).get(tp);
            List<Entry> out = new ArrayList<>();
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (consumer.position(tp, Duration.ofSeconds(10)) < end) {
                for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(200))) {
                    if (r.offset() >= end) continue;
                    Header h = r.headers().lastHeader("sync-id");
                    String id = h == null || h.value() == null ? null : new String(h.value(), StandardCharsets.UTF_8);
                    out.add(new Entry(id, r.key(), r.value()));
                }
                if (System.nanoTime() > deadline) throw new java.util.concurrent.TimeoutException("kafka read of " + topic);
            }
            return out;
        }
    }

    private final class NatsSink extends AppendSink {
        private final String stream, subject;
        NatsSink(String stream, String subject) { this.stream = stream; this.subject = subject; }
        public String kind() { return "nats"; }
        public String place() { return subject; }
        public String yaml(String sumPath) { return "{ nats: { subject: " + subject + " } }"; }
        public List<Entry> entries() throws Exception {
            StreamInfo si = jsm.getStreamInfo(stream);
            long first = si.getStreamState().getFirstSequence(), last = si.getStreamState().getLastSequence();
            List<Entry> out = new ArrayList<>();
            if (si.getStreamState().getMsgCount() == 0) return out;
            for (long seq = Math.max(1, first); seq <= last; seq++) {
                MessageInfo mi;
                try {
                    mi = jsm.getMessage(stream, seq);
                } catch (JetStreamApiException e) {
                    if (e.getErrorCode() == 404) continue;   // deleted sequence
                    throw e;
                }
                Headers h = mi.getHeaders();
                String id = h == null ? null : h.getLast("Nats-Msg-Id");
                String key = h == null ? null : h.getLast("Sync-Key");
                byte[] d = mi.getData();
                out.add(new Entry(id, key, d == null ? "" : new String(d, StandardCharsets.UTF_8)));
            }
            return out;
        }
    }

    private final class PgAppendSink extends AppendSink {
        private final String table;
        private final PgConn pg = new PgConn();
        PgAppendSink(String table) { this.table = table; }
        public String kind() { return "postgres.append"; }
        public String place() { return table; }
        public String yaml(String sumPath) { return "{ postgres: { table: " + table + ", mode: append } }"; }
        public List<Entry> entries() throws Exception {
            return pg.with(c -> {
                List<Entry> out = new ArrayList<>();
                try (Statement s = c.createStatement();
                     ResultSet rs = s.executeQuery("select id, key, body from " + table + " order by seq")) {
                    while (rs.next()) out.add(new Entry(rs.getString(1), rs.getString(2), rs.getString(3)));
                }
                return out;
            });
        }
    }

    private final class PgApplySink extends ApplySink {
        private final String table;
        private final PgConn pg = new PgConn();
        PgApplySink(String table) { this.table = table; }
        public String kind() { return "postgres.apply"; }
        public String place() { return table; }
        public String yaml(String sumPath) {
            return "{ postgres: { table: " + table + ", mode: apply" + (sumPath != null ? ", sum: " + yamlQuote(sumPath) : "") + " } }";
        }
        public Map<String, State> states() throws Exception {
            return pg.with(c -> {
                Map<String, State> out = new LinkedHashMap<>();
                try (Statement s = c.createStatement();
                     ResultSet rs = s.executeQuery("select key, last, count, sum from " + table + " order by key")) {
                    while (rs.next()) {
                        out.put(rs.getString(1), new State(rs.getString(2), rs.getLong(3), rs.getLong(4), Map.of(), null));
                    }
                }
                return out;
            });
        }
    }

    private final class CbAppendSink extends AppendSink {
        private final String feed;
        CbAppendSink(String feed) { this.feed = feed; }
        public String kind() { return "couchbase.append"; }
        public String place() { return feed; }
        public String yaml(String sumPath) { return "{ couchbase: { feed: " + feed + ", mode: append } }"; }
        public List<Entry> entries() throws Exception {
            List<Entry> out = new ArrayList<>();
            for (byte[] raw : readFeed(feed)) {
                JsonNode n = JSON.readTree(raw);
                out.add(new Entry(text(n, "id"), text(n, "key"), n.has("body") ? jsonText(n.get("body")) : null));
            }
            return out;
        }
    }

    private final class CbApplySink extends ApplySink {
        private final String prefix;
        /** Ids seen before: a range scan lags behind fresh writes (couchstore persistence), so a seen id stays until a get says it is gone. */
        private final Set<String> known = new java.util.concurrent.ConcurrentSkipListSet<>();
        CbApplySink(String prefix) { this.prefix = prefix; }
        public String kind() { return "couchbase.apply"; }
        public String place() { return prefix; }
        public String yaml(String sumPath) {
            return "{ couchbase: { prefix: " + prefix + ", mode: apply" + (sumPath != null ? ", sum: " + yamlQuote(sumPath) : "") + " } }";
        }
        public Map<String, State> states() throws Exception {
            String p = prefix + "::";
            known.addAll(scanIds(p));
            List<String> ids = new ArrayList<>(known);
            GetOptions go = GetOptions.getOptions().withExpiry(true).transcoder(RawJsonTranscoder.INSTANCE);
            List<CompletableFuture<GetResult>> fs = new ArrayList<>(ids.size());
            for (String id : ids) fs.add(collection.async().get(id, go));
            Map<String, State> out = new java.util.TreeMap<>();
            for (int i = 0; i < ids.size(); i++) {
                GetResult r;
                try {
                    r = fs.get(i).join();
                } catch (CompletionException e) {
                    if (isNotFound(e)) { known.remove(ids.get(i)); continue; }   // removed or expired
                    throw e;
                }
                JsonNode n = JSON.readTree(r.contentAsBytes());
                Map<String, Object> extra = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> f : n.properties()) {
                    String k = f.getKey();
                    if (!k.equals("last") && !k.equals("count") && !k.equals("sum")) {
                        extra.put(k, JSON.convertValue(f.getValue(), Object.class));
                    }
                }
                out.put(ids.get(i).substring(p.length()), new State(
                        n.has("last") ? jsonText(n.get("last")) : null,
                        n.path("count").asLong(0), n.path("sum").asLong(0),
                        Collections.unmodifiableMap(extra), r.expiryTime().orElse(null)));
            }
            return out;
        }
    }

    /** All document ids that start with the prefix, by a KV range scan (ids only). */
    List<String> scanIds(String prefix) {
        try (java.util.stream.Stream<ScanResult> s = collection.scan(ScanType.prefixScan(prefix),
                ScanOptions.scanOptions().idsOnly(true).concurrency(32))) {
            return s.map(ScanResult::id).sorted().collect(Collectors.toList());
        }
    }

    // ------------------------------------------------------------------ close

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (AutoCloseable c : closeables) { try { c.close(); } catch (Throwable ignore) { } }
        String lower = "v_" + runId + "_";

        // Kafka topics
        if (admin != null) {
            try {
                Set<String> del = new java.util.HashSet<>(topics);
                try {
                    for (String t : admin.listTopics().names().get(15, java.util.concurrent.TimeUnit.SECONDS)) {
                        if (t.startsWith(lower)) del.add(t);
                    }
                } catch (Throwable ignore) { }
                for (int attempt = 1; attempt <= 5 && !del.isEmpty(); attempt++) {
                    for (Map.Entry<String, org.apache.kafka.common.KafkaFuture<Void>> f
                            : admin.deleteTopics(del).topicNameValues().entrySet()) {
                        try {
                            f.getValue().get(15, java.util.concurrent.TimeUnit.SECONDS);
                            del.remove(f.getKey());
                        } catch (Throwable e) {
                            if (unwrap(e) instanceof UnknownTopicOrPartitionException) del.remove(f.getKey());
                        }
                    }
                    if (!del.isEmpty()) Thread.sleep(300L * attempt);
                }
            } catch (Throwable ignore) { }
        }

        // NATS streams
        if (jsm != null) {
            Set<String> del = new java.util.HashSet<>(streams);
            try {
                for (String s : jsm.getStreamNames()) if (s.startsWith("V_" + runId + "_")) del.add(s);
            } catch (Throwable ignore) { }
            for (String s : del) {
                for (int attempt = 1; attempt <= 3; attempt++) {
                    try { jsm.deleteStream(s); break; }
                    catch (JetStreamApiException e) { break; }   // not found or refused
                    catch (Throwable e) { try { Thread.sleep(200); } catch (InterruptedException x) { break; } }
                }
            }
        }

        // Postgres tables
        try (java.sql.Connection c = postgres(); Statement s = c.createStatement()) {
            s.execute("set lock_timeout = '10s'");
            Set<String> del = new java.util.HashSet<>(tables);
            try (ResultSet rs = s.executeQuery("select table_name from information_schema.tables where table_schema = current_schema()"
                    + " and table_name like '" + lower.replace("_", "\\_") + "%'")) {
                while (rs.next()) del.add(rs.getString(1));
            } catch (Throwable ignore) { }
            for (String t : del) {
                try { s.execute("drop table if exists " + t); } catch (Throwable ignore) { }
            }
        } catch (Throwable ignore) { }

        // Couchbase documents
        if (collection != null) {
            for (String f : feeds) {
                try {
                    for (long base = 1; ; base += CB_BATCH) {
                        boolean missing = false;
                        List<CompletableFuture<?>> fs = new ArrayList<>();
                        for (int i = 0; i < CB_BATCH; i++) fs.add(collection.async().remove(f + "::" + (base + i)));
                        for (CompletableFuture<?> x : fs) {
                            try { x.join(); } catch (CompletionException e) { if (isNotFound(e)) missing = true; }
                        }
                        if (missing) break;   // a feed has no gaps: a missing number is its end
                    }
                } catch (Throwable ignore) { }
            }
            // a range scan sees a write only after it is persisted (about 100-300 ms): stop after two empty scans 400 ms apart
            try {
                int empty = 0;
                for (int round = 0; round < 10 && empty < 2; round++) {
                    List<String> ids = scanIds(lower);
                    if (ids.isEmpty()) {
                        empty++;
                    } else {
                        empty = 0;
                        List<CompletableFuture<?>> fs = new ArrayList<>();
                        for (String id : ids) fs.add(collection.async().remove(id));
                        for (CompletableFuture<?> x : fs) { try { x.join(); } catch (Throwable ignore) { } }
                    }
                    if (empty < 2) Thread.sleep(400);
                }
            } catch (Throwable ignore) { }
        }

        try { if (producer != null) producer.close(Duration.ofSeconds(5)); } catch (Throwable ignore) { }
        try { if (admin != null) admin.close(Duration.ofSeconds(5)); } catch (Throwable ignore) { }
        try { if (nats != null) nats.close(); } catch (Throwable ignore) { }
        try { if (cluster != null) cluster.disconnect(Duration.ofSeconds(10)); } catch (Throwable ignore) { }
    }

    /** Everything of this run id that the servers still hold (for the self-check). Uses fresh clients. */
    static List<String> leftovers(String runId) throws Exception {
        List<String> out = new ArrayList<>();
        String lower = "v_" + runId + "_";
        Properties ap = new Properties();
        ap.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA_BOOTSTRAP);
        try (Admin a = Admin.create(ap)) {
            for (String t : a.listTopics().names().get()) if (t.startsWith(lower)) out.add("kafka topic " + t);
        }
        try (Connection n = Nats.connect(NATS_URL)) {
            for (String s : n.jetStreamManagement().getStreamNames()) if (s.startsWith("V_" + runId + "_")) out.add("nats stream " + s);
        }
        try (java.sql.Connection c = DriverManager.getConnection(PG_URL, PG_USER, PG_PASSWORD);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("select table_name from information_schema.tables where table_name like '"
                     + lower.replace("_", "\\_") + "%'")) {
            while (rs.next()) out.add("postgres table " + rs.getString(1));
        }
        Cluster cl = Cluster.connect(CB_CONNECTION, ClusterOptions.clusterOptions(CB_USER, CB_PASSWORD));
        try {
            Bucket b = cl.bucket(CB_BUCKET);
            b.waitUntilReady(Duration.ofSeconds(30));
            try (java.util.stream.Stream<ScanResult> s = b.defaultCollection().scan(ScanType.prefixScan(lower),
                    ScanOptions.scanOptions().idsOnly(true).concurrency(32))) {
                s.forEach(r -> out.add("couchbase doc " + r.id()));
            }
        } finally {
            cl.disconnect();
        }
        return out;
    }
}
