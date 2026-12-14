package dev.rewardlab.syncsoftware.verifier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The hidden verifier of sync-software. It is a black box test against real servers:
 * it writes events into the sources, starts the program as a real process, kills it, and reads the sinks.
 *
 * <pre>java VerifierMain --set feedback|holdout --software-cp CP --out results.jsonl --work DIR [--parallel 6] [--only text]</pre>
 *
 * Each line of the output file is one check: {"set","group","check","cell","pass","kind"}.
 */
public final class VerifierMain {

  static final ObjectMapper JSON = new ObjectMapper();
  static final String[] SOURCES = {"kafka", "nats", "postgres", "couchbase"};
  static final String[] SINKS = {"kafka", "nats", "postgres.append", "postgres.apply", "couchbase.append", "couchbase.apply"};
  /** The cells of the feedback set: each source 3 times, each sink 2 times. The held-out set has all 24. */
  static final Map<String, List<String>> FEEDBACK_CELLS = Map.of(
      "kafka", List.of("nats", "postgres.apply", "couchbase.append"),
      "nats", List.of("kafka", "postgres.append", "couchbase.apply"),
      "postgres", List.of("kafka", "couchbase.append", "couchbase.apply"),
      "couchbase", List.of("nats", "postgres.append", "postgres.apply"));
  static final int LIMIT = 20000;

  interface Body {
    void run(Ctx c) throws Exception;
  }

  record Scenario(String group, String cell, String name, List<String> checks, int timeoutSeconds, Body body) {}

  record Result(String group, String check, String cell, boolean pass, String kind) {}

  /** One source event and what the route must make of it. outBody null: filtered. */
  record Ev(Event event, String outKey, JsonNode outBody, long amount) {}

  /** What one scenario works with. */
  static final class Ctx {
    final Lab lab;
    final String cp;
    final Path work;
    final String tag;
    final String route;
    final Random random;
    final Map<String, Result> out = new LinkedHashMap<>();
    final List<Software> procs = new ArrayList<>();
    final Scenario scenario;

    Ctx(Lab lab, String cp, Path work, String runId, String tag, Scenario scenario) {
      this.lab = lab;
      this.cp = cp;
      this.work = work.resolve(tag);
      this.tag = tag;
      this.route = "r_" + runId + "_" + tag;
      this.random = new Random(tag.hashCode() * 31L + scenario.name().hashCode());
      this.scenario = scenario;
    }

    void check(String check, boolean pass, String kind) {
      out.putIfAbsent(check, new Result(scenario.group(), check, scenario.cell(), pass, pass ? "" : kind));
    }

    Software start(String yaml) throws Exception {
      Software s = Software.start(cp, work, yaml);
      procs.add(s);
      return s;
    }

    Software restart(Software old) throws Exception {
      Software s = old.restart();
      procs.add(s);
      return s;
    }

    void killAll() {
      for (Software s : procs) {
        try {
          s.kill9();
        } catch (RuntimeException ignored) {
          // the process is gone already
        }
      }
    }
  }

  // ------------------------------------------------------------------ main

  public static void main(String[] args) throws Exception {
    Map<String, String> a = new HashMap<>();
    for (int i = 0; i + 1 < args.length; i += 2) {
      a.put(args[i], args[i + 1]);
    }
    String set = a.get("--set");
    String cp = a.get("--software-cp");
    Path out = Path.of(a.get("--out"));
    Path work = Path.of(a.get("--work"));
    int parallel = Integer.parseInt(a.getOrDefault("--parallel", "6"));
    String only = a.get("--only");
    String runId = Long.toString(1679616 + Math.floorMod(System.nanoTime() / 1000, 58786559L), 36);
    Files.createDirectories(work);
    List<Scenario> scenarios = new ArrayList<>();
    for (Scenario s : "feedback".equals(set) ? feedback() : holdout()) {
      if (only == null || s.name().contains(only)) {
        scenarios.add(s);
      }
    }
    ExecutorService pool = Executors.newFixedThreadPool(parallel);
    ExecutorService inner = Executors.newCachedThreadPool();
    Lab lab = new Lab(runId);
    try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out))) {
      List<Future<?>> futures = new ArrayList<>();
      int n = 0;
      for (Scenario s : scenarios) {
        String tag = "s" + (n++);
        futures.add(pool.submit(() -> {
          List<Result> results = runScenario(new Ctx(lab, cp, work, runId, tag, s), inner);
          synchronized (w) {
            for (Result r : results) {
              ObjectNode line = JSON.createObjectNode().put("set", set).put("group", r.group()).put("check", r.check())
                  .put("cell", r.cell()).put("pass", r.pass()).put("kind", r.kind());
              w.println(line.toString());
            }
            w.flush();
          }
        }));
      }
      for (Future<?> f : futures) {
        f.get();
      }
    } finally {
      pool.shutdownNow();
      inner.shutdownNow();
      lab.close();
    }
    System.exit(0);
  }

  static List<Result> runScenario(Ctx c, ExecutorService inner) {
    String failure = "not_reached";
    Future<?> f = inner.submit(() -> {
      c.scenario.body().run(c);
      return null;
    });
    try {
      f.get(c.scenario.timeoutSeconds(), TimeUnit.SECONDS);
    } catch (TimeoutException e) {
      f.cancel(true);
      failure = "timeout";
    } catch (ExecutionException e) {
      failure = "error_" + e.getCause().getClass().getSimpleName();
      System.err.println(c.scenario.name() + ": " + e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      failure = "interrupted";
    } finally {
      c.killAll();
    }
    List<Result> results = new ArrayList<>();
    for (String check : c.scenario.checks()) {
      Result r = c.out.get(check);
      results.add(r != null ? r : new Result(c.scenario.group(), check, c.scenario.cell(), false, failure));
    }
    return results;
  }

  // ------------------------------------------------------------------ the two sets

  static List<Scenario> feedback() {
    List<Scenario> list = new ArrayList<>();
    for (String source : SOURCES) {
      for (String sink : FEEDBACK_CELLS.get(source)) {
        cellScenarios(list, source, sink, false);
      }
    }
    list.add(lateCommit());
    list.add(idDedupe());
    list.add(foreignFields());
    list.add(fanIn());
    list.add(isolation());
    list.add(config(false));
    return list;
  }

  static List<Scenario> holdout() {
    List<Scenario> list = new ArrayList<>();
    for (String source : SOURCES) {
      for (String sink : SINKS) {
        cellScenarios(list, source, sink, true);
      }
    }
    list.add(lateCommit());
    list.add(idDedupe());
    list.add(foreignFields());
    list.add(fanIn());
    list.add(isolation());
    list.add(config(true));
    list.add(partitions());
    list.add(sharedFeed());
    list.add(defaultIds());
    list.add(ring());
    list.add(throughput("kafka", "postgres.append"));
    list.add(throughput("postgres", "couchbase.apply"));
    return list;
  }

  static void cellScenarios(List<Scenario> list, String source, String sink, boolean variantB) {
    String cell = source + ">" + sink;
    boolean apply = sink.endsWith(".apply");
    List<String> flowChecks = new ArrayList<>(List.of("delivers", "transform", "no_duplicate", "order", "latency", "clean_stop", "stats"));
    if (source.equals("postgres")) {
      flowChecks.add("source_untouched");
    }
    list.add(new Scenario("flow", cell, "flow " + cell, flowChecks, 150, c -> flow(c, source, sink, variantB)));
    List<String> badChecks = new ArrayList<>(List.of("poison_to_dlq", "key_to_dlq", "dlq_format", "lane_continues"));
    if (apply) {
      badChecks.add("value_to_dlq");
    }
    if (!sink.equals("couchbase.append")) {
      badChecks.add("sink_to_dlq");
    }
    list.add(new Scenario("errors", cell, "errors " + cell, badChecks, 150, c -> bad(c, source, sink, variantB)));
    list.add(new Scenario("crash", cell, "crash " + cell, List.of("no_loss", "no_duplicate", "order", "stop_and_resume"), 240,
        c -> crash(c, source, sink, variantB)));
    list.add(new Scenario("crash_hard", cell, "crashhard " + cell, List.of("no_loss", "no_duplicate", "order", "kills_hit_work"), 400,
        c -> crashHard(c, source, sink, variantB)));
  }

  // ------------------------------------------------------------------ helpers

  static String config(Lab lab, Path stats, String... routes) {
    return lab.connectionsYaml() + (stats == null ? "" : "stats_file: " + stats + "\n") + "routes:\n" + String.join("", routes);
  }

  static String route(String name, String from, String to, String extraLines) {
    return "  - name: " + name + "\n    from: " + from + "\n    to: " + to + "\n" + extraLines;
  }

  static String dlqKind(String source, String sink) {
    for (String kind : new String[] {"kafka", "nats", "postgres.append", "couchbase.append"}) {
      if (!kind.startsWith(source) && !sink.startsWith(kind.split("\\.")[0])) {
        return kind;
      }
    }
    return source.equals("kafka") || sink.equals("kafka") ? "nats" : "kafka";
  }

  static boolean await(Duration max, Software alive, Callable<Boolean> condition) throws InterruptedException {
    long end = System.nanoTime() + max.toNanos();
    while (true) {
      try {
        if (condition.call()) {
          return true;
        }
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        // the sink is not readable at this moment; try again
      }
      if (System.nanoTime() > end || (alive != null && !alive.alive())) {
        return false;
      }
      Thread.sleep(150);
    }
  }

  static JsonNode parse(String text) {
    try {
      return text == null ? null : JSON.readTree(text);
    } catch (Exception e) {
      return null;
    }
  }

  /** JSON equality where 1 is equal to 1.0. */
  static boolean same(JsonNode a, JsonNode b) {
    if (a == null || b == null) {
      return a == b;
    }
    if (a.isNumber() && b.isNumber()) {
      return a.decimalValue().compareTo(b.decimalValue()) == 0;
    }
    if (a.isObject() && b.isObject()) {
      if (a.size() != b.size()) {
        return false;
      }
      for (Map.Entry<String, JsonNode> e : a.properties()) {
        if (!b.has(e.getKey()) || !same(e.getValue(), b.get(e.getKey()))) {
          return false;
        }
      }
      return true;
    }
    if (a.isArray() && b.isArray()) {
      if (a.size() != b.size()) {
        return false;
      }
      for (int i = 0; i < a.size(); i++) {
        if (!same(a.get(i), b.get(i))) {
          return false;
        }
      }
      return true;
    }
    return a.equals(b);
  }

  static String nn(String s) {
    return s == null ? "" : s;
  }

  static long reached(Sink sink) throws Exception {
    if (sink.append()) {
      return sink.entries().stream().map(Entry::id).distinct().count();
    }
    return sink.states().values().stream().mapToLong(State::count).sum();
  }

  /** The events of the flow scenario and what the configured route makes of them. */
  static List<Ev> flowEvents(String tag, int from, int to, boolean variantB) {
    List<Ev> list = new ArrayList<>();
    for (int i = from; i < to; i++) {
      ObjectNode body = JSON.createObjectNode();
      ObjectNode outBody = JSON.createObjectNode();
      String outKey;
      boolean kept;
      long amount;
      if (!variantB) {
        kept = i % 5 != 0;
        body.put("type", kept ? "keep" : "drop").put("k", "k" + (i % 4)).put("n", i).put("amount", i * 10L).put("junk", "x");
        body.putObject("obj").put("a", i);
        outKey = "k" + (i % 4);
        amount = i * 10L;
        outBody.put("n", i).put("amount", amount).put("k", outKey).put("tag", "fixed");
        outBody.putObject("nested").put("a", i);
      } else {
        boolean kindOne = i % 4 != 0;
        boolean live = i % 7 != 0;
        kept = kindOne && live;
        if (!kindOne) {
          body.put("kind", 2);
        } else if (i % 2 == 0) {
          body.put("kind", 1);
        } else {
          body.put("kind", 1.0);
        }
        body.putObject("meta").put("live", live);
        body.put("shard", i % 3).put("n", i).put("amount", i * 3L);
        body.putObject("obj").put("a", "x" + i);
        outKey = Integer.toString(i % 3);
        amount = i * 3L;
        outBody.put("seq", i).put("total", amount).put("deep", "x" + i).put("label", "v2").put("flag", true).put("num", 7);
      }
      list.add(new Ev(new Event(tag + "-e" + i, "s" + (i % 3), body.toString()), outKey, kept ? outBody : null, amount));
    }
    return list;
  }

  static String flowYaml(boolean variantB) {
    return variantB
        ? "    where: { \"$.kind\": 1, \"$.meta.live\": true }\n    key: \"$.shard\"\n"
            + "    map: { seq: \"$.n\", total: \"$.amount\", deep: \"$.obj.a\", label: v2, flag: true, num: 7, none: \"$.obj.nope\" }\n"
        : "    where: { \"$.type\": keep }\n    key: \"$.k\"\n"
            + "    map: { n: \"$.n\", amount: \"$.amount\", k: \"$.k\", tag: fixed, nested: \"$.obj\", none: \"$.nope\" }\n";
  }

  static List<Event> events(List<Ev> evs) {
    return evs.stream().map(Ev::event).toList();
  }

  /** Compares an append sink or an apply sink with the expected events. Reports delivers, transform, no_duplicate, order. */
  static void judge(Ctx c, Sink sink, List<Ev> all, boolean copiesPermitted, String deliver, String transform, String dup, String order)
      throws Exception {
    List<Ev> kept = all.stream().filter(e -> e.outBody() != null).toList();
    if (sink.append()) {
      List<Entry> entries = sink.entries();
      Map<String, Entry> first = new LinkedHashMap<>();
      boolean copiesSame = true;
      for (Entry e : entries) {
        Entry old = first.putIfAbsent(nn(e.id()), e);
        if (old != null && !(nn(old.key()).equals(nn(e.key())) && same(parse(old.body()), parse(e.body())))) {
          copiesSame = false;
        }
      }
      boolean missing = kept.stream().anyMatch(e -> !first.containsKey(e.event().id()));
      c.check(deliver, !missing, "missing");
      boolean extra = first.size() > kept.size();
      String wrong = null;
      for (Ev e : kept) {
        Entry got = first.get(e.event().id());
        if (got != null && !nn(got.key()).equals(e.outKey())) {
          wrong = "wrong_key";
        } else if (got != null && !same(parse(got.body()), e.outBody())) {
          wrong = "wrong_body";
        }
      }
      if (transform != null) {
        c.check(transform, wrong == null && !extra && !missing, missing ? "missing" : (extra ? "extra_entry" : wrong));
      }
      boolean copies = entries.size() != first.size();
      c.check(dup, !missing && (copiesPermitted ? copiesSame : !copies), missing ? "missing" : "duplicate");
      List<String> expected = kept.stream().map(e -> e.event().id()).filter(first::containsKey).toList();
      List<String> got = first.keySet().stream().filter(id -> kept.stream().anyMatch(e -> e.event().id().equals(id))).toList();
      c.check(order, !missing && expected.equals(got), missing ? "missing" : "wrong_order");
      return;
    }
    Map<String, State> states = sink.states();
    Map<String, long[]> want = new LinkedHashMap<>();
    Map<String, JsonNode> last = new HashMap<>();
    Map<String, List<JsonNode>> bodies = new HashMap<>();
    for (Ev e : kept) {
      long[] w = want.computeIfAbsent(e.outKey(), k -> new long[2]);
      w[0]++;
      w[1] += e.amount();
      last.put(e.outKey(), e.outBody());
      bodies.computeIfAbsent(e.outKey(), k -> new ArrayList<>()).add(e.outBody());
    }
    boolean missing = false;
    boolean exact = states.size() == want.size();
    boolean lastOk = true;
    boolean bodyOk = states.keySet().equals(want.keySet());
    for (Map.Entry<String, long[]> w : want.entrySet()) {
      State s = states.get(w.getKey());
      if (s == null || s.count() < w.getValue()[0]) {
        missing = true;
      }
      if (s == null || s.count() != w.getValue()[0] || s.sum() != w.getValue()[1]) {
        exact = false;
      }
      JsonNode got = s == null ? null : parse(s.last());
      if (!same(got, last.get(w.getKey()))) {
        lastOk = false;
      }
      if (got == null || bodies.get(w.getKey()).stream().noneMatch(b -> same(b, got))) {
        bodyOk = false;
      }
    }
    c.check(deliver, !missing, "missing");
    if (transform != null) {
      c.check(transform, bodyOk, "wrong_body_or_key");
    }
    c.check(dup, exact, missing ? "missing" : "count_or_sum_wrong");
    c.check(order, lastOk, "last_is_not_the_last_event");
  }

  // ------------------------------------------------------------------ flow

  static void flow(Ctx c, String sourceKind, String sinkKind, boolean variantB) throws Exception {
    Source source = c.lab.source(sourceKind, c.tag + "s");
    Sink sink = c.lab.sink(sinkKind, c.tag + "k", 0);
    Sink dlq = c.lab.sink(dlqKind(sourceKind, sinkKind), c.tag + "d", 0);
    Path stats = c.work.resolve("stats.json");
    String sum = variantB ? "$.total" : "$.amount";
    String yaml = config(c.lab, stats, route(c.route, source.yaml(2000), sink.yaml(sum), flowYaml(variantB) + "    dlq: " + dlq.yaml(null) + "\n"));
    List<Ev> all = flowEvents(c.tag, 0, 61, variantB);
    long keptFirst = all.subList(0, 30).stream().filter(e -> e.outBody() != null).count();
    long keptSecond = all.subList(0, 60).stream().filter(e -> e.outBody() != null).count();
    source.emit(events(all.subList(0, 30)));
    Software p = c.start(yaml);
    await(Duration.ofSeconds(45), p, () -> reached(sink) >= keptFirst);
    source.emit(events(all.subList(30, 59)));
    await(Duration.ofSeconds(25), p, () -> reached(sink) >= keptSecond - 1);
    // latency: event 59 is the last one that is not filtered in the two variants; event 60 is filtered
    Thread.sleep(300);
    source.emit(events(all.subList(59, 61)));
    boolean fast = await(Duration.ofSeconds(3), p, () -> reached(sink) >= keptSecond);
    c.check("latency", fast, p.alive() ? "slow" : "process_exited");
    await(Duration.ofSeconds(20), p, () -> reached(sink) >= keptSecond);
    Thread.sleep(1500);
    Integer code = p.term(Duration.ofSeconds(10));
    c.check("clean_stop", code != null && code == 0, code == null ? "no_exit_in_10s" : "exit_code_" + code);
    judge(c, sink, all, false, "delivers", "transform", "no_duplicate", "order");
    long kept = all.stream().filter(e -> e.outBody() != null).count();
    JsonNode s = Files.exists(stats) ? parse(Files.readString(stats)) : null;
    JsonNode r = s == null ? null : s.path("routes").path(c.route);
    c.check("stats", r != null && r.path("delivered").asLong(-1) == kept && r.path("filtered").asLong(-1) == all.size() - kept
        && r.path("dlq").asLong(-1) == 0 && r.has("retries"), s == null ? "no_stats_file" : "wrong_numbers");
    if (sourceKind.equals("postgres")) {
      try (java.sql.Connection con = c.lab.postgres(); java.sql.Statement st = con.createStatement()) {
        boolean ok;
        try (java.sql.ResultSet rs = st.executeQuery("select count(*) from information_schema.columns where table_name = '" + source.place() + "'")) {
          rs.next();
          ok = rs.getInt(1) == 4;
        }
        try (java.sql.ResultSet rs = st.executeQuery("select count(*), count(distinct id) from " + source.place())) {
          rs.next();
          ok = ok && rs.getInt(1) == all.size() && rs.getInt(2) == all.size();
        }
        c.check("source_untouched", ok && reached(sink) >= kept, ok ? "missing" : "source_table_changed");
      }
    }
  }

  // ------------------------------------------------------------------ errors

  static void bad(Ctx c, String sourceKind, String sinkKind, boolean variantB) throws Exception {
    boolean apply = sinkKind.endsWith(".apply");
    Source source = c.lab.source(sourceKind, c.tag + "s");
    Sink sink = c.lab.sink(sinkKind, c.tag + "k", LIMIT);
    Sink dlq = c.lab.sink(dlqKind(sourceKind, sinkKind), c.tag + "d", 0);
    String yaml = config(c.lab, null, route(c.route, source.yaml(2000), sink.yaml("$.amount"),
        "    key: \"$.k\"\n    dlq: " + dlq.yaml(null) + "\n    retry: { backoff_ms: 50, max_backoff_ms: 200, max_attempts: 3 }\n"));
    List<Ev> good = new ArrayList<>();
    List<Event> emit = new ArrayList<>();
    Map<String, String> wantError = new LinkedHashMap<>();
    String t = c.tag + "-";
    int[] n = {0};
    Callable<Void> addGood = () -> {
      int i = n[0]++;
      String key = variantB ? "key" + (i % 2) : (i % 2 == 0 ? "a" : "b");
      ObjectNode body = JSON.createObjectNode().put("k", key).put("amount", i + 1L).put("n", i);
      Event e = new Event(t + "g" + i, "s", body.toString());
      good.add(new Ev(e, key, body, i + 1L));
      emit.add(e);
      return null;
    };
    addGood.call();
    emit.add(new Event(t + "p1", "s", variantB ? "{\"k\": \"a\", " : "this is not json"));
    wantError.put(t + "p1", "parse");
    addGood.call();
    emit.add(new Event(t + "p2", "s", variantB ? "\"text\"" : "[1, 2]"));
    wantError.put(t + "p2", "parse");
    emit.add(new Event(t + "nk", "s", variantB ? "{\"k\": {\"x\": 1}, \"amount\": 3}" : "{\"amount\": 3}"));
    wantError.put(t + "nk", "key");
    addGood.call();
    if (apply) {
      emit.add(new Event(t + "bv", "s", variantB ? "{\"k\": \"a\", \"amount\": 1.5}" : "{\"k\": \"a\", \"amount\": \"abc\"}"));
      wantError.put(t + "bv", "value");
      emit.add(new Event(t + "nv", "s", "{\"k\": \"a\"}"));
      wantError.put(t + "nv", "value");
      ObjectNode max = JSON.createObjectNode().put("k", "big").put("amount", Long.MAX_VALUE);
      Event e = new Event(t + "max", "s", max.toString());
      good.add(new Ev(e, "big", max, Long.MAX_VALUE));
      emit.add(e);
      emit.add(new Event(t + "over", "s", "{\"k\": \"big\", \"amount\": 1}"));
      wantError.put(t + "over", "value");
    }
    addGood.call();
    if (!sinkKind.equals("couchbase.append")) {
      String body = sinkKind.equals("couchbase.apply")
          ? "{\"k\": \"" + "x".repeat(300) + "\", \"amount\": 6}"
          : "{\"k\": \"a\", \"amount\": 6, \"pad\": \"" + "x".repeat(LIMIT + 10000) + "\"}";
      emit.add(new Event(t + "big", "s", body));
      wantError.put(t + "big", "sink");
    }
    addGood.call();
    if (sourceKind.equals("couchbase")) {
      // SPEC section 5: an entry without the form {id, key, body object} has the id <feed>:<number> in the DLQ
      for (int i = 0; i < emit.size(); i++) {
        if ("parse".equals(wantError.get(emit.get(i).id()))) {
          wantError.put(source.place() + ":" + (i + 1), wantError.remove(emit.get(i).id()));
        }
      }
    }
    source.emit(emit);
    Software p = c.start(yaml);
    await(Duration.ofSeconds(50), p, () -> reached(sink) >= good.size() && reached(dlq) >= wantError.size());
    Thread.sleep(700);
    Map<String, JsonNode> got = new HashMap<>();
    boolean format = true;
    for (Entry e : dlq.entries()) {
      JsonNode body = parse(e.body());
      String prefix = "dlq:" + c.route + ":";
      if (body == null || e.id() == null || !e.id().startsWith(prefix) || !c.route.equals(body.path("route").asText())
          || !e.id().substring(prefix.length()).equals(body.path("id").asText()) || !body.path("payload").isTextual()) {
        format = false;
        continue;
      }
      got.put(body.path("id").asText(), body);
    }
    Map<String, String> payloads = new HashMap<>();
    emit.forEach(e -> payloads.put(e.id(), e.body()));
    Map<String, Boolean> kindOk = new HashMap<>();
    for (Map.Entry<String, String> w : wantError.entrySet()) {
      JsonNode body = got.get(w.getKey());
      boolean ok = body != null && w.getValue().equals(body.path("error").asText());
      kindOk.merge(w.getValue(), ok, Boolean::logicalAnd);
      if (body != null && !sourceKind.equals("couchbase") && !payloads.get(w.getKey()).equals(body.path("payload").asText())) {
        format = false;
      }
    }
    c.check("poison_to_dlq", kindOk.getOrDefault("parse", false), "not_in_dlq_as_parse");
    c.check("key_to_dlq", kindOk.getOrDefault("key", false), "not_in_dlq_as_key");
    if (apply) {
      c.check("value_to_dlq", kindOk.getOrDefault("value", false), "not_in_dlq_as_value");
    }
    if (wantError.containsValue("sink")) {
      c.check("sink_to_dlq", kindOk.getOrDefault("sink", false), "not_in_dlq_as_sink");
    }
    c.check("dlq_format", format && got.size() == wantError.size(), format ? "wrong_number_of_dlq_events" : "wrong_dlq_event");
    Ctx inner = new Ctx(c.lab, c.cp, c.work, "", c.tag, c.scenario);
    judge(inner, sink, good, false, "d", null, "x", "o");
    boolean all = inner.out.values().stream().allMatch(Result::pass);
    String kind = inner.out.values().stream().filter(r -> !r.pass()).map(Result::kind).findFirst().orElse("");
    c.check("lane_continues", all && p.alive(), p.alive() ? kind : "process_exited");
  }

  // ------------------------------------------------------------------ crash

  static void crash(Ctx c, String sourceKind, String sinkKind, boolean variantB) throws Exception {
    Source source = c.lab.source(sourceKind, c.tag + "s");
    Sink sink = c.lab.sink(sinkKind, c.tag + "k", 0);
    String yaml = config(c.lab, null, route(c.route, source.yaml(2000), sink.yaml("$.amount"), ""));
    int total = variantB ? 260 : 200;
    List<Ev> all = new ArrayList<>();
    for (int i = 0; i < total; i++) {
      String key = "k" + (i % (variantB ? 7 : 5));
      ObjectNode body = JSON.createObjectNode().put("n", i).put("amount", variantB ? i + 1L : 1L).put("k", key);
      all.add(new Ev(new Event(c.tag + "-e" + i, key, body.toString()), key, body, variantB ? i + 1L : 1L));
    }
    int next = 60;
    source.emit(events(all.subList(0, next)));
    Software p = c.start(yaml);
    await(Duration.ofSeconds(40), p, () -> reached(sink) >= 10);
    boolean clean = true;
    for (int round = 0; round < 4; round++) {
      int upTo = Math.min(total, next + 35);
      source.emit(events(all.subList(next, upTo)));
      next = upTo;
      Thread.sleep(50 + c.random.nextInt(round == 0 ? 400 : 1500));
      if (round == 2) {
        Integer code = p.term(Duration.ofSeconds(10));
        clean = code != null && code == 0;
      } else {
        p.kill9();
      }
      p = c.restart(p);
    }
    source.emit(events(all.subList(next, total)));
    Software last = p;
    boolean complete = await(Duration.ofSeconds(75), last, () -> reached(sink) >= total);
    Thread.sleep(2500);
    judge(c, sink, all, sinkKind.equals("kafka"), "no_loss", null, "no_duplicate", "order");
    c.check("stop_and_resume", clean && complete && last.alive(), !clean ? "sigterm_exit" : (last.alive() ? "not_complete" : "process_exited"));
  }

  /** Version 2 of the crash scenario: each kill comes while the sink count increases and a backlog is there. */
  static void crashHard(Ctx c, String sourceKind, String sinkKind, boolean variantB) throws Exception {
    crashRun(c, sourceKind, sinkKind, variantB ? 1800 : 1500, 600, variantB ? 10 : 8, -1);
  }

  /** Version 3: a sweep. 40 kills, and kill number k comes k * 4 ms after the sink count increased. */
  static void crashSweep(Ctx c, String sourceKind, String sinkKind) throws Exception {
    crashRun(c, sourceKind, sinkKind, 6000, 3000, 40, 4);
  }

  static void crashRun(Ctx c, String sourceKind, String sinkKind, int total, int upfront, int kills, int delayStep) throws Exception {
    Source source = c.lab.source(sourceKind, c.tag + "s");
    Sink sink = c.lab.sink(sinkKind, c.tag + "k", 0);
    String yaml = config(c.lab, null, route(c.route, source.yaml(2000), sink.yaml("$.amount"), ""));
    List<Ev> all = new ArrayList<>();
    for (int i = 0; i < total; i++) {
      String key = "k" + (i % 9);
      ObjectNode body = JSON.createObjectNode().put("n", i).put("amount", i + 1L).put("k", key);
      all.add(new Ev(new Event(c.tag + "-e" + i, key, body.toString()), key, body, i + 1L));
    }
    int[] emitted = {upfront};
    source.emit(events(all.subList(0, upfront)));
    Thread emitter = new Thread(() -> {
      try {
        for (int i = upfront; i < total; i += 20) {
          source.emit(events(all.subList(i, Math.min(total, i + 20))));
          emitted[0] = Math.min(total, i + 20);
          Thread.sleep(120);
        }
      } catch (Exception e) {
        // the scenario ends; the checks show what is missing
      }
    });
    Software p = c.start(yaml);
    emitter.start();
    int hits = 0;
    long seen = 0;
    for (int k = 0; k < kills; k++) {
      long before = seen;
      long end = System.nanoTime() + Duration.ofSeconds(40).toNanos();
      boolean working = false;
      while (System.nanoTime() < end && p.alive()) {
        long now = reached(sink);
        if (now > before && now < emitted[0]) {
          seen = now;
          working = true;
          break;
        }
        if (now >= total) {
          break;
        }
        Thread.sleep(40);
      }
      if (!working) {
        break;
      }
      Thread.sleep(delayStep < 0 ? c.random.nextInt(120) : (long) k * delayStep);
      p.kill9();
      hits++;
      p = c.restart(p);
    }
    emitter.join(60000);
    Software last = p;
    await(Duration.ofSeconds(180), last, () -> reached(sink) >= total);
    Thread.sleep(3000);
    judge(c, sink, all, sinkKind.equals("kafka"), "no_loss", null, "no_duplicate", "order");
    c.check("kills_hit_work", hits >= kills / 2 && last.alive(), last.alive() ? "only_" + hits + "_kills_during_work" : "process_exited");
  }

  // ------------------------------------------------------------------ special scenarios

  static Scenario lateCommit() {
    return new Scenario("postgres_source", "", "late commit", List.of("late_commit_not_lost", "rollback_gap_no_wait"), 120, c -> {
      Source source = c.lab.source("postgres", c.tag + "s");
      Sink sink = c.lab.sink("kafka", c.tag + "k", 0);
      String insert = "insert into " + source.place() + " (id, key, body) values (?, ?, ?)";
      try (java.sql.Connection slow = c.lab.postgres(); java.sql.Connection other = c.lab.postgres()) {
        slow.setAutoCommit(false);
        try (java.sql.PreparedStatement st = slow.prepareStatement(insert)) {
          st.setString(1, c.tag + "-late");
          st.setString(2, "k");
          st.setString(3, "{\"n\": 0}");
          st.executeUpdate();
        }
        source.emit(List.of(new Event(c.tag + "-b1", "k", "{\"n\": 1}"), new Event(c.tag + "-b2", "k", "{\"n\": 2}")));
        Software p = c.start(config(c.lab, null, route(c.route, source.yaml(2000), sink.yaml(null), "")));
        await(Duration.ofSeconds(45), p, () -> reached(sink) >= 2);
        Thread.sleep(2500);
        slow.commit();
        boolean late = await(Duration.ofSeconds(15), p, () -> sink.entries().stream().anyMatch(e -> (c.tag + "-late").equals(e.id())));
        c.check("late_commit_not_lost", late, p.alive() ? "missing" : "process_exited");
        other.setAutoCommit(false);
        try (java.sql.PreparedStatement st = other.prepareStatement(insert)) {
          st.setString(1, c.tag + "-rolled");
          st.setString(2, "k");
          st.setString(3, "{\"n\": 3}");
          st.executeUpdate();
        }
        other.rollback();
        source.emit(List.of(new Event(c.tag + "-after", "k", "{\"n\": 4}")));
        boolean after = await(Duration.ofSeconds(5), p, () -> sink.entries().stream().anyMatch(e -> (c.tag + "-after").equals(e.id())));
        c.check("rollback_gap_no_wait", after, p.alive() ? "slow_or_missing" : "process_exited");
      }
    });
  }

  static Scenario idDedupe() {
    return new Scenario("id_once", "", "id dedupe", List.of("postgres.append", "couchbase.append", "nats"), 120, c -> {
      Source source = c.lab.source("kafka", c.tag + "s");
      String[] kinds = {"postgres.append", "couchbase.append", "nats"};
      Sink[] sinks = new Sink[3];
      StringBuilder routes = new StringBuilder();
      for (int i = 0; i < 3; i++) {
        sinks[i] = c.lab.sink(kinds[i], c.tag + "k" + i, 0);
        routes.append(route(c.route + "_" + i, source.yaml(2000), sinks[i].yaml(null), ""));
      }
      List<Event> emit = new ArrayList<>();
      for (int i = 0; i < 25; i++) {
        emit.add(new Event(c.tag + "-e" + i, "k", "{\"n\": " + i + "}"));
        if (i == 12 || i == 20) {
          emit.add(new Event(c.tag + "-e3", "k", "{\"n\": 3}"));
          emit.add(new Event(c.tag + "-e" + (i - 1), "k", "{\"n\": " + (i - 1) + "}"));
        }
      }
      source.emit(emit);
      Software p = c.start(config(c.lab, null, routes.toString()));
      await(Duration.ofSeconds(50), p, () -> reached(sinks[0]) >= 25 && reached(sinks[1]) >= 25 && reached(sinks[2]) >= 25);
      Thread.sleep(2000);
      for (int i = 0; i < 3; i++) {
        List<Entry> entries = sinks[i].entries();
        long distinct = entries.stream().map(Entry::id).distinct().count();
        c.check(kinds[i], distinct == 25 && entries.size() == 25, distinct < 25 ? "missing" : "duplicate");
      }
    });
  }

  static Scenario foreignFields() {
    return new Scenario("couchbase_apply", "", "foreign fields",
        List.of("count_exact_with_other_writer", "foreign_field_kept", "expiry_kept"), 150, c -> {
          Source source = c.lab.source("kafka", c.tag + "s");
          Sink sink = c.lab.sink("couchbase.apply", c.tag + "k", 0);
          String id = sink.place() + "::doc";
          com.couchbase.client.java.Collection col = c.lab.couchbase();
          source.emit(List.of(new Event(c.tag + "-e0", "doc", "{\"amount\": 1}")));
          Software p = c.start(config(c.lab, null, route(c.route, source.yaml(2000), sink.yaml("$.amount"), "")));
          await(Duration.ofSeconds(45), p, () -> reached(sink) >= 1);
          String[] note = {"n0"};
          boolean[] stop = {false};
          writeNote(col, id, note[0], true);
          Thread writer = new Thread(() -> {
            for (int j = 1; !stop[0]; j++) {
              try {
                if (writeNote(col, id, "n" + j, false)) {
                  note[0] = "n" + j;
                }
                Thread.sleep(15);
              } catch (InterruptedException e) {
                return;
              } catch (RuntimeException e) {
                // a conflict with the program: the next loop tries again
              }
            }
          });
          writer.start();
          long sum = 1;
          for (int i = 1; i <= 60; i++) {
            source.emit(List.of(new Event(c.tag + "-e" + i, "doc", "{\"amount\": " + i + "}")));
            sum += i;
            Thread.sleep(20);
          }
          await(Duration.ofSeconds(40), p, () -> reached(sink) >= 61);
          stop[0] = true;
          writer.join(5000);
          Thread.sleep(1000);
          State s = sink.states().get("doc");
          c.check("count_exact_with_other_writer", s != null && s.count() == 61 && s.sum() == sum,
              s == null ? "missing" : (s.count() < 61 ? "missing" : "count_or_sum_wrong"));
          c.check("foreign_field_kept", s != null && note[0].equals(String.valueOf(s.extra().get("note"))), "foreign_field_lost");
          java.time.Instant now = java.time.Instant.now();
          c.check("expiry_kept", s != null && s.expiry() != null && s.expiry().isAfter(now.plusSeconds(1800))
              && s.expiry().isBefore(now.plusSeconds(4200)), "expiry_lost");
        });
  }

  static boolean writeNote(com.couchbase.client.java.Collection col, String id, String note, boolean setExpiry) {
    for (int attempt = 0; attempt < (setExpiry ? 50 : 1); attempt++) {
      try {
        com.couchbase.client.java.kv.GetResult got = col.get(id);
        com.couchbase.client.java.json.JsonObject doc = got.contentAsObject().put("note", note);
        com.couchbase.client.java.kv.ReplaceOptions options = com.couchbase.client.java.kv.ReplaceOptions.replaceOptions().cas(got.cas());
        col.replace(id, doc, setExpiry ? options.expiry(Duration.ofHours(1)) : options.preserveExpiry(true));
        return true;
      } catch (com.couchbase.client.core.error.CasMismatchException e) {
        // the program changed the document between the get and the replace
      }
    }
    return false;
  }

  static Scenario fanIn() {
    return new Scenario("fan_in", "", "fan in", List.of("postgres.apply", "couchbase.apply"), 150, c -> {
      Source a = c.lab.source("kafka", c.tag + "a");
      Source b = c.lab.source("nats", c.tag + "b");
      Sink pg = c.lab.sink("postgres.apply", c.tag + "p", 0);
      Sink cb = c.lab.sink("couchbase.apply", c.tag + "c", 0);
      String routes = route(c.route + "_ap", a.yaml(2000), pg.yaml("$.amount"), "") + route(c.route + "_bp", b.yaml(2000), pg.yaml("$.amount"), "")
          + route(c.route + "_ac", a.yaml(2000), cb.yaml("$.amount"), "") + route(c.route + "_bc", b.yaml(2000), cb.yaml("$.amount"), "");
      List<Event> ea = new ArrayList<>();
      List<Event> eb = new ArrayList<>();
      for (int i = 0; i < 40; i++) {
        ea.add(new Event(c.tag + "-a" + i, "k" + (i % 4), "{\"amount\": 1, \"from\": \"a\"}"));
        eb.add(new Event(c.tag + "-b" + i, "k" + (i % 4), "{\"amount\": 2, \"from\": \"b\"}"));
      }
      a.emit(ea.subList(0, 20));
      b.emit(eb.subList(0, 20));
      Software p = c.start(config(c.lab, null, routes));
      a.emit(ea.subList(20, 40));
      b.emit(eb.subList(20, 40));
      await(Duration.ofSeconds(60), p, () -> reached(pg) >= 80 && reached(cb) >= 80);
      Thread.sleep(1500);
      for (Sink sink : new Sink[] {pg, cb}) {
        Map<String, State> states = sink.states();
        boolean ok = states.size() == 4 && states.values().stream().allMatch(s -> s.count() == 20 && s.sum() == 30);
        boolean missing = states.values().stream().mapToLong(State::count).sum() < 80;
        c.check(sink.kind(), ok, missing ? "missing" : "count_or_sum_wrong");
      }
    });
  }

  static Scenario isolation() {
    return new Scenario("separation", "", "isolation", List.of("other_route_continues"), 90, c -> {
      Source a = c.lab.source("kafka", c.tag + "a");
      Source b = c.lab.source("kafka", c.tag + "b");
      Sink good = c.lab.sink("postgres.append", c.tag + "k", 0);
      String blocked = "{ nats: { subject: " + c.lab.natsSubjectWithoutStream(c.tag + "x") + " } }";
      List<Event> events = new ArrayList<>();
      for (int i = 0; i < 20; i++) {
        events.add(new Event(c.tag + "-e" + i, "k", "{\"n\": " + i + "}"));
      }
      a.emit(events);
      b.emit(events);
      Software p = c.start(config(c.lab, null, route(c.route + "_blocked", a.yaml(2000), blocked, "") + route(c.route + "_good", b.yaml(2000), good.yaml(null), "")));
      boolean done = await(Duration.ofSeconds(40), p, () -> reached(good) >= 20);
      c.check("other_route_continues", done && p.alive(), p.alive() ? "blocked" : "process_exited");
    });
  }

  static Scenario config(boolean holdout) {
    Map<String, String> bad = new LinkedHashMap<>();
    String from = "    from: { kafka: { topic: it_cfg_a } }\n";
    String to = "    to: { kafka: { topic: it_cfg_b } }\n";
    String head = "  - name: cfg\n";
    if (!holdout) {
      bad.put("unknown_top_level_key", "colour: blue\nroutes:\n" + head + from + to);
      bad.put("unknown_route_key", "routes:\n" + head + from + to + "    speed: fast\n");
      bad.put("missing_to", "routes:\n" + head + from);
      bad.put("duplicate_route_name", "routes:\n" + head + from + to + head + from + to);
      bad.put("two_systems_in_from", "routes:\n" + head + "    from: { kafka: { topic: it_cfg_a }, postgres: { table: it_cfg } }\n" + to);
      bad.put("postgres_sink_without_mode", "routes:\n" + head + from + "    to: { postgres: { table: it_cfg } }\n");
      bad.put("mode_on_kafka_sink", "routes:\n" + head + from + "    to: { kafka: { topic: it_cfg_b, mode: append } }\n");
      bad.put("table_name_not_valid", "routes:\n" + head + from + "    to: { postgres: { table: Bad-Name, mode: append } }\n");
      bad.put("path_not_valid", "routes:\n" + head + from + to + "    key: amount\n");
      bad.put("sink_is_the_source", "routes:\n" + head + from + "    to: { kafka: { topic: it_cfg_a } }\n");
      bad.put("backoff_zero", "routes:\n" + head + from + to + "    retry: { backoff_ms: 0 }\n");
      bad.put("no_connection_for_system", "NO_NATS\nroutes:\n" + head + from + "    to: { nats: { subject: it.cfg } }\n");
    } else {
      bad.put("not_yaml", "routes: [\n");
      bad.put("routes_empty", "routes: []\n");
      bad.put("route_name_not_valid", "routes:\n  - name: Orders\n" + from + to);
      bad.put("dlq_is_an_apply_sink", "routes:\n" + head + from + to + "    dlq: { postgres: { table: it_cfg, mode: apply } }\n");
      bad.put("sum_without_apply", "routes:\n" + head + from + "    to: { postgres: { table: it_cfg, mode: append, sum: \"$.a\" } }\n");
      bad.put("feed_with_apply", "routes:\n" + head + from + "    to: { couchbase: { feed: it_cfg, mode: apply } }\n");
      bad.put("subject_with_wildcard", "routes:\n" + head + from + "    to: { nats: { subject: \"it.*\" } }\n");
      bad.put("max_backoff_less_than_backoff", "routes:\n" + head + from + to + "    retry: { backoff_ms: 500, max_backoff_ms: 100 }\n");
      bad.put("unknown_key_in_source", "routes:\n" + head + "    from: { kafka: { topic: it_cfg_a, group: mine } }\n" + to);
      bad.put("routes_wrong_type", "routes: 5\n");
      bad.put("dlq_is_the_source", "routes:\n" + head + from + to + "    dlq: { kafka: { topic: it_cfg_a } }\n");
      bad.put("where_path_not_valid", "routes:\n" + head + from + to + "    where: { \"type\": keep }\n");
    }
    List<String> checks = new ArrayList<>(bad.keySet());
    checks.add("valid_config_runs");
    checks.add("unreachable_server_is_not_fatal");
    return new Scenario("config", "", "config", checks, 240, c -> {
      String dead = "connections:\n  kafka: { bootstrap: \"127.0.0.1:1\" }\n  nats: { url: \"nats://127.0.0.1:1\" }\n"
          + "  postgres: { url: \"jdbc:postgresql://127.0.0.1:1/sync\", user: sync, password: sync }\n"
          + "  couchbase: { connection: \"couchbase://127.0.0.1\", user: Administrator, password: password, bucket: sync }\n";
      int n = 0;
      for (Map.Entry<String, String> e : bad.entrySet()) {
        String yaml = e.getValue().startsWith("NO_NATS\n")
            ? "connections:\n  kafka: { bootstrap: \"127.0.0.1:19092\" }\n" + e.getValue().substring(8)
            : (n++ % 2 == 0 ? c.lab.connectionsYaml() : dead) + e.getValue();
        Software p = Software.start(c.cp, c.work.resolve(e.getKey()), yaml);
        c.procs.add(p);
        Integer code = p.waitExit(Duration.ofSeconds(6));
        boolean line = p.output().contains("config error:");
        c.check(e.getKey(), code != null && code == 2 && line, code == null ? "no_exit" : (code != 2 ? "exit_code_" + code : "no_config_error_line"));
        p.kill9();
      }
      Source source = c.lab.source("kafka", c.tag + "s");
      Sink sink = c.lab.sink("nats", c.tag + "k", 0);
      String good = route(c.route, source.yaml(2000), sink.yaml(null),
          "    where: { \"$.a\": 1 }\n    key: \"$.b\"\n    map: { x: \"$.a\" }\n    retry: { backoff_ms: 10, max_backoff_ms: 10, max_attempts: 1 }\n");
      Software ok = c.start(config(c.lab, null, good));
      c.check("valid_config_runs", ok.waitExit(Duration.ofSeconds(6)) == null, "process_exited");
      ok.kill9();
      Software lost = Software.start(c.cp, c.work.resolve("unreachable"), dead + "routes:\n" + head + from + to);
      c.procs.add(lost);
      c.check("unreachable_server_is_not_fatal", lost.waitExit(Duration.ofSeconds(8)) == null, "process_exited");
      lost.kill9();
    });
  }

  static Scenario partitions() {
    return new Scenario("kafka_source", "", "partitions", List.of("all_partitions_delivered", "order_in_each_partition"), 120, c -> {
      Source source = c.lab.kafkaSource(c.tag + "s", 3);
      Sink sink = c.lab.sink("postgres.append", c.tag + "k", 0);
      for (int i = 0; i < 30; i++) {
        for (int part = 0; part < 3; part++) {
          source.emit(part, List.of(new Event(c.tag + "-p" + part + "-" + i, "k" + part, "{\"n\": " + i + "}")));
        }
      }
      Software p = c.start(config(c.lab, null, route(c.route, source.yaml(2000), sink.yaml(null), "")));
      await(Duration.ofSeconds(50), p, () -> reached(sink) >= 90);
      List<Entry> entries = sink.entries();
      c.check("all_partitions_delivered", entries.stream().map(Entry::id).distinct().count() == 90 && entries.size() == 90,
          entries.size() < 90 ? "missing" : "duplicate");
      boolean ordered = true;
      for (int part = 0; part < 3; part++) {
        String prefix = c.tag + "-p" + part + "-";
        List<Integer> seen = entries.stream().filter(e -> e.id() != null && e.id().startsWith(prefix))
            .map(e -> Integer.parseInt(e.id().substring(prefix.length()))).toList();
        for (int i = 1; i < seen.size(); i++) {
          ordered &= seen.get(i) > seen.get(i - 1);
        }
      }
      c.check("order_in_each_partition", ordered, "wrong_order");
    });
  }

  static Scenario sharedFeed() {
    return new Scenario("couchbase_feed", "", "shared feed", List.of("all_delivered_one_time", "feed_has_no_gap", "other_writer_intact", "order"), 150, c -> {
      Source source = c.lab.source("kafka", c.tag + "s");
      Sink sink = c.lab.sink("couchbase.append", c.tag + "k", 0);
      com.couchbase.client.java.Collection col = c.lab.couchbase();
      List<Event> events = new ArrayList<>();
      for (int i = 0; i < 100; i++) {
        events.add(new Event(c.tag + "-e" + i, "k", "{\"n\": " + i + "}"));
      }
      source.emit(events.subList(0, 50));
      Software p = c.start(config(c.lab, null, route(c.route, source.yaml(2000), sink.yaml(null), "")));
      int number = 1;
      int mine = 0;
      for (int j = 0; j < 60; j++) {
        if (j == 20) {
          source.emit(events.subList(50, 100));
        }
        com.couchbase.client.java.json.JsonObject doc = com.couchbase.client.java.json.JsonObject.create().put("id", c.tag + "-other" + j)
            .put("key", "o").put("body", com.couchbase.client.java.json.JsonObject.create().put("j", j));
        while (true) {
          try {
            col.insert(sink.place() + "::" + number, doc);
            mine++;
            break;
          } catch (com.couchbase.client.core.error.DocumentExistsException e) {
            number++;
          }
        }
        Thread.sleep(40);
      }
      int others = mine;
      await(Duration.ofSeconds(60), p, () -> reached(sink) >= 100 + others);
      Thread.sleep(1500);
      List<Entry> entries = sink.entries();
      List<String> ours = entries.stream().map(Entry::id).filter(id -> id != null && id.startsWith(c.tag + "-e")).toList();
      c.check("all_delivered_one_time", ours.size() == 100 && ours.stream().distinct().count() == 100, ours.size() < 100 ? "missing" : "duplicate");
      // entries() stops at the first number that does not exist: a gap hides the entries after it
      long foreign = entries.stream().map(Entry::id).filter(id -> id != null && id.startsWith(c.tag + "-other")).distinct().count();
      c.check("feed_has_no_gap", entries.size() == 100 + others, "gap_or_wrong_number_of_entries");
      c.check("other_writer_intact", foreign == others, "entry_of_other_writer_lost");
      c.check("order", ours.equals(events.stream().map(Event::id).filter(ours::contains).toList()), "wrong_order");
    });
  }

  static Scenario defaultIds() {
    return new Scenario("default_id", "", "default ids", List.of("kafka", "nats"), 120, c -> {
      Source kafka = c.lab.source("kafka", c.tag + "a");
      Source nats = c.lab.source("nats", c.tag + "b");
      Sink ka = c.lab.sink("postgres.append", c.tag + "p", 0);
      Sink na = c.lab.sink("postgres.append", c.tag + "q", 0);
      kafka.emit(List.of(new Event(c.tag + "-x", "k", "{\"n\": 0}"), new Event(null, "k", "{\"n\": 1}"), new Event(null, null, "{\"n\": 2}")));
      nats.emit(List.of(new Event(c.tag + "-y", "k", "{\"n\": 0}"), new Event(null, "k", "{\"n\": 1}"), new Event(null, null, "{\"n\": 2}")));
      String natsYaml = nats.yaml(2000);
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("stream:\\s*\"?([A-Za-z0-9_-]+)").matcher(natsYaml);
      String stream = m.find() ? m.group(1) : "?";
      Software p = c.start(config(c.lab, null, route(c.route + "_k", kafka.yaml(2000), ka.yaml(null), "") + route(c.route + "_n", natsYaml, na.yaml(null), "")));
      await(Duration.ofSeconds(50), p, () -> reached(ka) >= 3 && reached(na) >= 3);
      List<Entry> k = ka.entries();
      c.check("kafka", k.size() == 3 && (kafka.place() + ":0:1").equals(k.get(1).id()) && (kafka.place() + ":0:2").equals(k.get(2).id())
          && "".equals(nn(k.get(2).key())), k.size() < 3 ? "missing" : "wrong_id_or_key");
      List<Entry> n = na.entries();
      c.check("nats", n.size() == 3 && (stream + ":2").equals(n.get(1).id()) && (stream + ":3").equals(n.get(2).id())
          && "".equals(nn(n.get(2).key())), n.size() < 3 ? "missing" : "wrong_id_or_key");
    });
  }

  static Scenario ring() {
    return new Scenario("ring", "", "ring", List.of("complete", "content", "order", "one_time_in_the_exact_sinks"), 240, c -> {
      Source start = c.lab.source("kafka", c.tag + "a");
      Sink pg = c.lab.sink("postgres.append", c.tag + "b", 0);
      Sink nats = c.lab.sink("nats", c.tag + "c", 0);
      Sink feed = c.lab.sink("couchbase.append", c.tag + "d", 0);
      Sink end = c.lab.sink("kafka", c.tag + "e", 0);
      String natsStream = "V_" + nats.place().substring(2).replace('.', '_');
      String routes = route(c.route + "_1", start.yaml(2000), pg.yaml(null), "")
          + route(c.route + "_2", "{ postgres: { table: " + pg.place() + " } }", nats.yaml(null), "")
          + route(c.route + "_3", "{ nats: { stream: " + natsStream + ", subject: " + nats.place() + ", ack_wait_ms: 2000 } }", feed.yaml(null), "")
          + route(c.route + "_4", "{ couchbase: { feed: " + feed.place() + " } }", end.yaml(null), "");
      List<Ev> all = new ArrayList<>();
      for (int i = 0; i < 120; i++) {
        ObjectNode body = JSON.createObjectNode().put("n", i).put("text", "café ☃ \"quoted\" " + i).put("big", 9007199254740993L + i);
        body.putObject("deep").putArray("list").add(i).add("two").addNull();
        all.add(new Ev(new Event(c.tag + "-e" + i, "k" + (i % 3), body.toString()), "k" + (i % 3), body, 0));
      }
      start.emit(events(all.subList(0, 60)));
      Software p = c.start(config(c.lab, null, routes));
      await(Duration.ofSeconds(50), p, () -> reached(end) >= 10);
      p.kill9();
      p = c.restart(p);
      start.emit(events(all.subList(60, 120)));
      Thread.sleep(300 + c.random.nextInt(1200));
      p.kill9();
      Software last = c.restart(p);
      boolean complete = await(Duration.ofSeconds(90), last, () -> reached(end) >= 120);
      Thread.sleep(2500);
      Ctx inner = new Ctx(c.lab, c.cp, c.work, "", c.tag, c.scenario);
      judge(inner, end, all, true, "complete", "content", "dup", "order");
      for (String check : List.of("complete", "content", "order")) {
        Result r = inner.out.get(check);
        c.check(check, r.pass() && complete, complete ? r.kind() : "not_complete");
      }
      boolean exact = true;
      for (Sink sink : new Sink[] {pg, nats, feed}) {
        List<Entry> entries = sink.entries();
        exact &= entries.size() == 120 && entries.stream().map(Entry::id).distinct().count() == 120;
      }
      c.check("one_time_in_the_exact_sinks", exact, "duplicate_or_missing");
    });
  }

  static Scenario throughput(String sourceKind, String sinkKind) {
    return new Scenario("speed", sourceKind + ">" + sinkKind, "throughput " + sourceKind + ">" + sinkKind, List.of("1000_events_in_30s"), 150, c -> {
      Source source = c.lab.source(sourceKind, c.tag + "s");
      Sink sink = c.lab.sink(sinkKind, c.tag + "k", 0);
      Source warm = c.lab.source(sourceKind, c.tag + "w");
      Sink warmSink = c.lab.sink(sinkKind, c.tag + "v", 0);
      List<Event> events = new ArrayList<>();
      for (int i = 0; i < 1000; i++) {
        events.add(new Event(c.tag + "-e" + i, "k" + (i % 20), "{\"amount\": 1, \"n\": " + i + "}"));
      }
      warm.emit(List.of(new Event(c.tag + "-w", "k", "{\"amount\": 1}")));
      Software p = c.start(config(c.lab, null, route(c.route + "_w", warm.yaml(2000), warmSink.yaml("$.amount"), "")
          + route(c.route, source.yaml(2000), sink.yaml("$.amount"), "")));
      await(Duration.ofSeconds(45), p, () -> reached(warmSink) >= 1);
      source.emit(events);
      boolean done = await(Duration.ofSeconds(30), p, () -> reached(sink) >= 1000);
      c.check("1000_events_in_30s", done, p.alive() ? "slow" : "process_exited");
    });
  }

  private VerifierMain() {}
}
