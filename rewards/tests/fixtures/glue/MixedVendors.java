package com.example.glue;

import java.util.List;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import java.sql.Connection;
import static io.nats.client.Nats.connect;

// Uses kafka (line 4), postgres (line 6) and nats (line 7): 2 points at line 6.
class MixedVendors {
    void send(KafkaProducer<String, String> p, Connection c) { }
}
