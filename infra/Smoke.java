import java.sql.*; import java.time.Duration; import java.util.*;
import org.apache.kafka.clients.admin.*; import org.apache.kafka.clients.producer.*; import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.serialization.*;
import io.nats.client.*; import io.nats.client.api.*;
import com.couchbase.client.java.*; import com.couchbase.client.java.json.JsonObject;
public class Smoke {
  public static void main(String[] a) throws Exception {
    long t = System.currentTimeMillis();
    try (java.sql.Connection c = DriverManager.getConnection("jdbc:postgresql://127.0.0.1:55432/sync", "sync", "sync"); Statement s = c.createStatement(); ResultSet r = s.executeQuery("select version()")) { r.next(); System.out.println("postgres ok: " + r.getString(1).substring(0, 16) + " " + (System.currentTimeMillis() - t) + " ms"); }
    t = System.currentTimeMillis();
    Properties p = new Properties(); p.put("bootstrap.servers", "127.0.0.1:19092");
    try (Admin ad = Admin.create(p)) {
      String topic = "smoke_" + System.nanoTime();
      ad.createTopics(List.of(new NewTopic(topic, 2, (short) 1))).all().get();
      Properties pp = new Properties(); pp.putAll(p); pp.put("key.serializer", StringSerializer.class.getName()); pp.put("value.serializer", StringSerializer.class.getName());
      try (KafkaProducer<String, String> prod = new KafkaProducer<>(pp)) { prod.send(new ProducerRecord<>(topic, "k", "{\"a\":1}")).get(); }
      Properties cp = new Properties(); cp.putAll(p); cp.put("group.id", "smoke"); cp.put("auto.offset.reset", "earliest"); cp.put("key.deserializer", StringDeserializer.class.getName()); cp.put("value.deserializer", StringDeserializer.class.getName());
      try (KafkaConsumer<String, String> cons = new KafkaConsumer<>(cp)) { cons.subscribe(List.of(topic)); int n = 0; long end = System.currentTimeMillis() + 15000; while (n == 0 && System.currentTimeMillis() < end) n = cons.poll(Duration.ofMillis(200)).count(); System.out.println("kafka ok: read " + n + " record, " + (System.currentTimeMillis() - t) + " ms"); }
      ad.deleteTopics(List.of(topic)).all().get();
    }
    t = System.currentTimeMillis();
    try (io.nats.client.Connection nc = Nats.connect("nats://127.0.0.1:4222")) {
      JetStreamManagement jsm = nc.jetStreamManagement(); String st = "SMOKE" + System.nanoTime();
      jsm.addStream(StreamConfiguration.builder().name(st).subjects(st + ".>").storageType(StorageType.Memory).build());
      PublishAck ack = nc.jetStream().publish(st + ".x", "{\"a\":1}".getBytes());
      System.out.println("nats ok: seq " + ack.getSeqno() + ", " + (System.currentTimeMillis() - t) + " ms"); jsm.deleteStream(st);
    }
    t = System.currentTimeMillis();
    Cluster cl = Cluster.connect("couchbase://127.0.0.1", "Administrator", "password");
    Bucket b = cl.bucket("sync"); b.waitUntilReady(Duration.ofSeconds(30)); com.couchbase.client.java.Collection col = b.defaultCollection();
    String id = "smoke::" + System.nanoTime(); col.insert(id, JsonObject.create().put("a", 1));
    System.out.println("couchbase ok: " + col.get(id).contentAsObject() + ", " + (System.currentTimeMillis() - t) + " ms"); col.remove(id); cl.disconnect();
  }
}
