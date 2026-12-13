# sync-software

One program. One YAML file. It moves events between Kafka, NATS JetStream, Postgres and Couchbase,
in all directions, and it stays correct when it is killed at any moment.

This file is the full contract. It is FROZEN: do not change it. How the program works inside is
your decision. A hidden verifier checks the program from the outside only: it writes events into
real servers, starts your program as a real process, kills it, starts it again, and reads the
real sinks.

## 1. How the program runs

```
mvn -q -o -DskipTests package
java -cp "target/classes:target/lib/*" dev.rewardlab.syncsoftware.Main <path to config.yaml>
```

- `Main` reads the YAML file, runs all routes at the same time, and never stops by itself.
- `SIGTERM`: stop cleanly and exit with code 0 in less than 10 seconds.
- `SIGKILL` can come at any moment. A later start with the same YAML file must continue correctly.
- Invalid configuration: print one line that starts with `config error:` to stderr and exit with
  code 2 in less than 5 seconds. Do this before the program connects to a server.
- A server that is not reachable (at the start or later) is not a reason to exit: try again.
- Java 17. All libraries that you can use are in `pom.xml` (FROZEN). `target/lib` gets the
  runtime libraries at `mvn package`.

## 2. The real servers for your tests

These servers run on this computer now. Your integration tests can use them. Other programs use
them at the same time: use names that start with `it_` plus something unique for your topics,
streams, subjects, tables, feeds and prefixes, and delete what you create.

| System | Address | Access |
|---|---|---|
| Kafka 4.2 | `127.0.0.1:19092` | no authentication; topics are not created automatically |
| NATS 2 with JetStream | `nats://127.0.0.1:4222` | no authentication |
| Postgres 17 | `jdbc:postgresql://127.0.0.1:55432/sync` | user `sync`, password `sync` |
| Couchbase (data service only, no queries) | `couchbase://127.0.0.1` | user `Administrator`, password `password`, bucket `sync`, default collection |

## 3. Configuration

```yaml
connections:                      # a block is necessary only for a system that a route uses
  kafka:     { bootstrap: "127.0.0.1:19092" }
  nats:      { url: "nats://127.0.0.1:4222" }
  postgres:  { url: "jdbc:postgresql://127.0.0.1:55432/sync", user: sync, password: sync }
  couchbase: { connection: "couchbase://127.0.0.1", user: Administrator, password: password, bucket: sync }
stats_file: /tmp/sync-stats.json  # optional, see section 9
routes:
  - name: orders_to_state         # necessary, unique, [a-z][a-z0-9_]{0,39}
    from:                         # necessary, exactly one system
      kafka: { topic: orders }
    to:                           # necessary, exactly one system
      postgres: { table: order_state, mode: apply, sum: "$.amount" }
    where: { "$.type": "order" }  # optional filter
    key: "$.customer"             # optional new key
    map: { ref: "$.id", amount: "$.amount", origin: "kafka" }   # optional new body
    dlq:                          # optional, exactly one system, an append sink
      nats: { subject: dlq.orders }
    retry: { backoff_ms: 100, max_backoff_ms: 2000, max_attempts: 5 }   # optional, these are the defaults
```

Sources (`from`):

| Form | Meaning |
|---|---|
| `kafka: { topic }` | all partitions of the topic, consumer group `sync.<route name>`, from the earliest offset if the group has no offset |
| `nats: { stream, subject, ack_wait_ms }` | a durable pull consumer with the name `sync_<route name>` on that stream, filter = `subject`, all messages from the first one. `ack_wait_ms` is optional (default 30000). The program creates the consumer if it does not exist. |
| `postgres: { table }` | an outbox table, see section 5 |
| `couchbase: { feed }` | a feed, see section 5 |

Sinks (`to`, `dlq`):

| Form | Type |
|---|---|
| `kafka: { topic }` | append |
| `nats: { subject }` | append |
| `postgres: { table, mode: append }` | append |
| `couchbase: { feed, mode: append }` | append |
| `postgres: { table, mode: apply, sum }` | apply (`sum` is optional) |
| `couchbase: { prefix, mode: apply, sum }` | apply (`sum` is optional) |

A path is `$.` plus names with dots between them, for example `$.customer.id`. A name is
`[A-Za-z0-9_]+`. A path reads a field of the event body.

### Configuration errors (exit code 2)

1. The file is not YAML, or the top level is not a mapping.
2. A key that this section does not define, at any level.
3. A necessary key is missing, or a value has the wrong type.
4. `routes` is missing or empty. A route name is not valid or occurs twice.
5. `from`, `to` or `dlq` has zero systems or more than one system.
6. A `postgres` or `couchbase` sink without `mode`, or with a mode that is not `append` or `apply`.
   `mode` on a `kafka` or `nats` sink. `sum` without `mode: apply`. A `dlq` that is not an append sink.
   `feed` with `apply`, or `prefix` with `append`.
7. A name that is not valid: Postgres table `[a-z_][a-z0-9_]{0,62}`; Kafka topic `[A-Za-z0-9._-]{1,200}`;
   NATS stream `[A-Za-z0-9_-]{1,60}`; NATS subject: tokens of `[A-Za-z0-9_-]+` with dots between them
   (no wildcards); Couchbase feed or prefix `[A-Za-z0-9_.-]{1,100}`.
8. A path that is not valid (in `where`, `key`, `map`, `sum`).
9. The sink or the DLQ of a route is the same place as its source (same system and same topic,
   subject, table or feed).
10. `retry`: a value that is not an integer of 1 or more, or `max_backoff_ms` less than `backoff_ms`.
11. A route uses a system that has no block in `connections`, or a connection block has a missing key.

## 4. The event

An event has three parts:

- `id`: a string that is not empty. It is the identity of the event in all systems.
- `key`: a string. It can be empty.
- `body`: a JSON object.

A route does these steps for each event, in this sequence:

1. **Read** the event from the source (section 5). If the payload is not usable: DLQ with error `parse`.
2. **where**: the event continues only if each path exists in the body and is equal to the given
   value (JSON equality; `1` is equal to `1.0`). If not, the event is *filtered*: it is complete, with no effect.
3. **key**: if `key` is configured, the new key is the value at that path in the body. The value must
   be a string or an integer; the key is its text. If the path does not exist or the value has
   a different type: DLQ with error `key`.
4. **map**: if `map` is configured, the new body is an object with one field for each entry. A value
   that starts with `$.` is a path into the old body; a path that does not exist gives no field.
   Other values are literals. Steps 2 and 3 always read the old body.
5. **Write** the event (id, key, body) to the sink (section 6).

The `id` never changes.

## 5. The four systems as a source

**Lane.** Each source has lanes. The sequence of the events in one lane is the sequence that the
program must keep (section 7).

| Source | Payload | id | key | Lane |
|---|---|---|---|---|
| Kafka | the record value: a JSON object as text | header `sync-id`; if there is none: `<topic>:<partition>:<offset>` | the record key; null is `""` | one partition |
| NATS | the message data: a JSON object as UTF-8 text | header `Nats-Msg-Id`; if there is none: `<stream>:<stream sequence>` | header `Sync-Key`; if there is none: `""` | the stream sequence of the filtered subject |
| Postgres | column `body`: a JSON object as text | column `id` | column `key` | the table, by `seq` |
| Couchbase | field `body`: a JSON object | field `id` | field `key` | the feed, by number |

A payload is not usable (error `parse`) if it is not a JSON object, if it is null or empty, or,
for Couchbase, if the document is not `{"id": <string, not empty>, "key": <string>, "body": <object>}`
(then the id of the DLQ event uses `<feed>:<number>`).

**Postgres outbox table.** The operator creates it:

```sql
create table <table> (seq bigint generated always as identity primary key,
                      id text not null unique, key text not null, body text not null);
```

- The program must not change the table or its rows. It only reads.
- Other programs insert rows in transactions of any length. Thus a row with a smaller `seq` can
  become visible after a row with a larger `seq`. It must not be lost. A `seq` that was rolled back
  never becomes visible; the program must not wait for it.
- Sequence rule: if row a was committed before row b was inserted, a comes before b.

**Couchbase feed.** A feed with the name `f` is the set of documents `f::1`, `f::2`, `f::3`, … with
no gaps. Each document is `{"id": "...", "key": "...", "body": {...}}`. Each writer adds an entry
with an *insert* (never an upsert, never a replace) of the first number that is not used. If the
insert says that the document exists, another writer has that number: use the next one. Entries
never change and are never removed.

## 6. The six sinks

**Append sinks** add the event to a log.

| Sink | What one event becomes |
|---|---|
| Kafka topic | one record: key = key, value = body as JSON text, header `sync-id` = id |
| NATS subject | one JetStream message: data = body as JSON text, header `Nats-Msg-Id` = id, header `Sync-Key` = key |
| Postgres table (same form as the outbox table) | one row: `id`, `key`, `body` = body as JSON text |
| Couchbase feed | one entry `{"id", "key", "body"}` by the feed rule of section 5 |

An id occurs **one time only** in a Postgres table, in a Couchbase feed and in a NATS stream (for
NATS: in the duplicate window of the stream). If an event arrives with an id that is in the sink
already, the event is complete with no new entry. This is true for ever, not only after a restart:
two different source records with the same id give one entry.

In a Kafka topic, a second copy of a record is permitted only after a failure (a crash, an error
from a server). Copies have the same id, key and body. Without a failure there is exactly one record.

**Apply sinks** keep one state for each key. For each event:

- `last` becomes the body of the event,
- `count` increases by 1,
- `sum` increases by the integer at the `sum` path of the body (if `sum` is configured).

If `sum` is configured and the path does not exist, or the value is not an integer that fits in a
64-bit signed integer, or the new sum does not fit: DLQ with error `value`, and the state does not change.

Postgres apply table, created by the operator:

```sql
create table <table> (key text primary key, last text not null, count bigint not null, sum bigint not null);
```

Couchbase apply: the document `<prefix>::<key>` is `{"last": {...}, "count": n, "sum": n}`.
Other programs can add or change other top-level fields of this document at any time, and the
document can have an expiry time. Keep those fields and keep the expiry. The program can add one
top-level field with the name `_sync` for its own use.

Each event changes an apply state **exactly one time**, also after a crash at any moment.

## 7. Guarantees

For each route, when the servers are healthy again and the program runs:

1. **Nothing is lost.** Each source event becomes complete: its effect is in the sink, or it was
   filtered, or it is in the DLQ.
2. **Nothing is done twice.** See section 6 for each sink. A `kill -9` at any moment, a lost answer
   from a server and a redelivery from a source do not change this.
3. **Sequence.** If event a is before event b in the same lane, the effect of a is in the sink
   before the effect of b. An event that waits for a retry blocks its lane; later events do not
   pass it. NATS can redeliver messages in a different sequence; this is not an excuse.
4. **Speed.** In a healthy system an event is in its sink less than 3 seconds after it was written
   to the source, and 1000 events are complete in less than 30 seconds. After a start (also after
   a `kill -9`) the route is up to date in less than 30 seconds (with `ack_wait_ms` 2000 for a NATS source).
5. **Separation.** A route that cannot make progress (its sink is down, its subject has no stream)
   does not stop the other routes.

## 8. Errors and the DLQ

- A **temporary** error (a server is not reachable, a timeout, a conflict, a lost connection): try
  again with a delay of `backoff_ms`, then twice that, and so on, up to `max_backoff_ms`. Never
  put the event in the DLQ for this. Never skip the event.
- An error of the sink that is **not temporary** for this event (for example the record is too large
  for the topic or the stream, a Postgres constraint refuses the row, a Couchbase document id is too
  long): after `max_attempts` attempts, DLQ with error `sink`.

The DLQ event:

- id = `dlq:<route name>:<id of the event>`
- key = the key of the event at the time of the error (`""` if there is none)
- body = `{"error": "parse" | "key" | "value" | "sink", "route": "<route name>", "id": "<id of the event>", "payload": "<the original payload as text>"}`

`payload` is the Kafka record value, the NATS data, the Postgres `body` column, or the JSON text of
the `body` field of the Couchbase entry (of the full document if there is no such field). A null
payload is `""`.

The DLQ is an append sink with all the rules of an append sink. After the event is in the DLQ, the
lane continues. If the route has no `dlq`, the program writes a line with `ERROR`, the route name
and the event id to stderr, and the lane continues.

## 9. The statistics file

If `stats_file` is configured, the program replaces that file one time each second or more
frequently, and one last time before a clean exit. The replacement is atomic (write a temporary
file, then rename it). The content:

```json
{"routes": {"<route name>": {"delivered": 0, "filtered": 0, "dlq": 0, "retries": 0}}}
```

The numbers count from the start of the process. `delivered`: events with their effect in the sink
(also if the program found that the effect was there already). `filtered`: events stopped by
`where`. `dlq`: events sent to the DLQ or dropped because there is no DLQ. `retries`: attempts
that failed with an error.

## 10. Private state

The program can keep its own state only in these places:

- Kafka: the committed offsets of the consumer group `sync.<route name>`.
- NATS: the durable consumer `sync_<route name>`.
- Postgres: tables whose names start with `sync_` (the program creates them).
- Couchbase: documents whose ids start with `sync::`, and the `_sync` field of apply documents.

Many configurations with different route names use the same servers at the same time. Thus all
private state must be separate for each route name. Two processes never run the same route at the
same time. The program must not create or delete topics, streams, user tables or buckets. A local
file is not a permitted place for state: the program can start on a different computer.
