package com.example.glue;

import java.util.*;
import java.util.concurrent.*;

class GrowingState {
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();      // positive: put, never removed
    private final List<String> auditLog = new ArrayList<>();                      // positive: this.add
    private final java.util.Set<Long> seen = new HashSet<>();                    // positive: qualified type
    private final Map<String, Long> cache = new HashMap<>();                      // negative: removed
    private final Deque<Job> jobs = new ArrayDeque<>();                           // negative: polled
    private final Map<String, Integer> counts = new HashMap<>();                  // negative: entrySet().removeIf
    private final Set<String> names = new TreeSet<>();                            // negative: filled in constructor only
    private List<String> batch = new ArrayList<>();                               // negative: replaced
    private final Map<String, Integer> refs = new HashMap<>();                    // negative: computeIfPresent can remove
    private final Map<String, Integer> limited = new HashMap<>();                 // negative: size is checked
    private final Map<String, Long> lru = new LinkedHashMap<>(16, 0.75f, true) {  // negative: evicts
        protected boolean removeEldestEntry(Map.Entry<String, Long> e) { return size() > 100; }
    };
    private final Queue<String> pending = new ConcurrentLinkedQueue<>();          // negative: iterator remove
    private final Map<String, String> readOnly = new HashMap<>();                 // negative: never grows
    private final List<String> shadowed = new ArrayList<>();                      // negative: only a local grows
    private final String label = "x";                                             // negative: not a collection
    private final Map<String, Long> hits = new HashMap<>();                       // positive: merge never removes

    GrowingState(Collection<String> initial) {
        names.addAll(initial);
    }

    void open(String id, Session s) { sessions.put(id, s); }

    void audit(String line) { this.auditLog.add(line); }

    void mark(long id) { seen.add(id); }

    void cachePut(String k, long v) { cache.put(k, v); }
    void evict(String k) { cache.remove(k); }

    void submit(Job j) { jobs.offer(j); }
    Job next() { return jobs.poll(); }

    void inc(String k) { counts.merge(k, 1, (a, b) -> a + b); }
    void prune() { counts.entrySet().removeIf(e -> e.getValue() == 0); }

    void collect(String s) { batch.add(s); }
    List<String> flush() { List<String> out = batch; batch = new ArrayList<>(); return out; }

    void retain(String k) { refs.merge(k, 1, Integer::sum); }
    void release(String k) { refs.computeIfPresent(k, (key, n) -> n == 1 ? null : n - 1); }

    void limit(String k) { if (limited.size() < 1000) { limited.put(k, 1); } }

    void touch(String k) { lru.put(k, 1L); }

    void enqueue(String s) { pending.add(s); }
    void drain() {
        Iterator<String> it = pending.iterator();
        while (it.hasNext()) { handle(it.next()); it.remove(); }
    }

    void hit(String k) { hits.merge(k, 1L, Long::sum); }

    String read(String k) { return readOnly.get(k); }

    List<String> local() {
        List<String> shadowed = new ArrayList<>();
        shadowed.add(label);
        return shadowed;
    }

    // Negative: a builder lives for one build.
    static class QueryBuilder {
        private final List<String> parts = new ArrayList<>();
        QueryBuilder where(String p) { parts.add(p); return this; }
    }
}
