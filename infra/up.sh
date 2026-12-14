#!/bin/zsh
# Starts the four real servers for the experiment on this computer. Safe to run again. It never removes data.
#   Postgres 17 (Homebrew binaries, private data directory)  127.0.0.1:55432  db sync, user sync, password sync
#   Kafka 4.x   (Homebrew, KRaft, private data directory)    127.0.0.1:19092
#   NATS with JetStream (Docker, official image)             127.0.0.1:4222
#   Couchbase Community (Docker, official image)             127.0.0.1:8091 / 11210  bucket sync, Administrator / password
# These are throwaway local test servers. Do not give them real data.
set -u
ROOT=${0:a:h:h}
D=${SYNC_RUN:-$ROOT/run}/infra
PGBIN=${PGBIN:-/opt/homebrew/opt/postgresql@17/bin}
KBIN=${KBIN:-/opt/homebrew/opt/kafka/bin}
mkdir -p $D/logs

# ---------- Postgres ----------
if ! $PGBIN/pg_isready -q -h 127.0.0.1 -p 55432; then
  if [ ! -d $D/pgdata ]; then
    # the superuser gets a random password that is not stored: a superuser can run shell commands, and the
    # code that the agent writes connects as the user "sync", which is not a superuser
    ADMIN=$(openssl rand -hex 24)
    print -n $ADMIN > $D/pgpw
    $PGBIN/initdb -D $D/pgdata -U pgroot --pwfile=$D/pgpw --auth=scram-sha-256 -E UTF8 >$D/logs/initdb.log 2>&1
    rm -f $D/pgpw
    cat >> $D/pgdata/postgresql.conf <<CONF
port = 55432
listen_addresses = '127.0.0.1'
unix_socket_directories = ''
max_connections = 300
fsync = off
full_page_writes = off
CONF
    $PGBIN/pg_ctl -D $D/pgdata -l $D/logs/postgres.log -w start >/dev/null 2>&1
    PGPASSWORD=$ADMIN $PGBIN/psql -h 127.0.0.1 -p 55432 -U pgroot -d postgres -qc "create role sync login password 'sync' createdb"
    PGPASSWORD=$ADMIN $PGBIN/createdb -h 127.0.0.1 -p 55432 -U pgroot -O sync sync
  else
    $PGBIN/pg_ctl -D $D/pgdata -l $D/logs/postgres.log -w start >/dev/null 2>&1
  fi
fi
echo "postgres: $($PGBIN/pg_isready -h 127.0.0.1 -p 55432)"

# ---------- Kafka ----------
if ! lsof -nP -iTCP:19092 -sTCP:LISTEN >/dev/null 2>&1; then
  if [ ! -f $D/kafka.properties ]; then
    cat > $D/kafka.properties <<CONF
process.roles=broker,controller
node.id=1
controller.quorum.bootstrap.servers=127.0.0.1:19093
listeners=PLAINTEXT://127.0.0.1:19092,CONTROLLER://127.0.0.1:19093
inter.broker.listener.name=PLAINTEXT
advertised.listeners=PLAINTEXT://127.0.0.1:19092,CONTROLLER://127.0.0.1:19093
controller.listener.names=CONTROLLER
listener.security.protocol.map=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT
log.dirs=$D/kafka-data
num.partitions=1
offsets.topic.replication.factor=1
offsets.topic.num.partitions=8
share.coordinator.state.topic.replication.factor=1
share.coordinator.state.topic.min.isr=1
transaction.state.log.replication.factor=1
transaction.state.log.min.isr=1
group.initial.rebalance.delay.ms=0
auto.create.topics.enable=false
delete.topic.enable=true
log.retention.hours=24
CONF
    $KBIN/kafka-storage format --standalone -t $($KBIN/kafka-storage random-uuid) -c $D/kafka.properties >$D/logs/kafka-format.log 2>&1
  fi
  LOG_DIR=$D/logs/kafka KAFKA_HEAP_OPTS="-Xmx768m -Xms256m" nohup $KBIN/kafka-server-start $D/kafka.properties >$D/logs/kafka.out 2>&1 &
  echo $! > $D/kafka.pid
  for i in {1..60}; do lsof -nP -iTCP:19092 -sTCP:LISTEN >/dev/null 2>&1 && break; sleep 1; done
fi
echo "kafka: $(lsof -nP -iTCP:19092 -sTCP:LISTEN >/dev/null 2>&1 && echo listening on 19092 || echo NOT listening)"

# ---------- Docker ----------
if ! docker info >/dev/null 2>&1; then
  open -g -a Docker
  for i in {1..90}; do docker info >/dev/null 2>&1 && break; sleep 2; done
fi

# ---------- NATS ----------
if ! docker ps --format '{{.Names}}' | grep -qx ss-nats; then
  docker start ss-nats >/dev/null 2>&1 || docker run -d --name ss-nats -p 127.0.0.1:4222:4222 -p 127.0.0.1:8222:8222 nats:latest -js -m 8222 >$D/logs/nats-run.log 2>&1
fi
for i in {1..30}; do curl -s -o /dev/null --max-time 2 http://127.0.0.1:8222/healthz && break; sleep 1; done
echo "nats: $(curl -s --max-time 2 http://127.0.0.1:8222/healthz)"

# ---------- Couchbase ----------
if ! docker ps --format '{{.Names}}' | grep -qx ss-couchbase; then
  docker start ss-couchbase >/dev/null 2>&1 || docker run -d --name ss-couchbase -p 127.0.0.1:8091-8097:8091-8097 -p 127.0.0.1:9123:9123 \
    -p 127.0.0.1:11207:11207 -p 127.0.0.1:11210:11210 -p 127.0.0.1:11280:11280 couchbase:community >$D/logs/couchbase-run.log 2>&1
fi
for i in {1..120}; do curl -s -o /dev/null --max-time 2 http://127.0.0.1:8091/ui/index.html && break; sleep 2; done
CB="docker exec ss-couchbase couchbase-cli"
if ! curl -s --max-time 3 -u Administrator:password http://127.0.0.1:8091/pools/default/buckets/sync | grep -q '"name":"sync"'; then
  ${=CB} node-init -c 127.0.0.1 -u Administrator -p password --node-init-hostname 127.0.0.1 >>$D/logs/couchbase-init.log 2>&1
  ${=CB} cluster-init -c 127.0.0.1 --cluster-username Administrator --cluster-password password --services data --cluster-ramsize 768 >>$D/logs/couchbase-init.log 2>&1
  ${=CB} bucket-create -c 127.0.0.1 -u Administrator -p password --bucket sync --bucket-type couchbase --storage-backend couchstore \
    --bucket-ramsize 512 --bucket-replica 0 --enable-flush 1 --wait >>$D/logs/couchbase-init.log 2>&1
fi
# a client on the host must reach the node through 127.0.0.1, not through the container address
NODE=$(curl -s --max-time 5 -u Administrator:password http://127.0.0.1:8091/pools/default | grep -o '"hostname":"[^"]*"' | head -n 1 | cut -d'"' -f4 | cut -d: -f1)
[ -n "$NODE" ] && ${=CB} setting-alternate-address -c 127.0.0.1 -u Administrator -p password --set --node $NODE --hostname 127.0.0.1 >>$D/logs/couchbase-init.log 2>&1
echo "couchbase: $(curl -s --max-time 3 -u Administrator:password http://127.0.0.1:8091/pools/default/buckets/sync | grep -o '"name":"sync"' | head -n 1)"
