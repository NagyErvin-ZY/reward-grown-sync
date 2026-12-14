package org.apache.kafka.example;

import java.util.Map;
import java.sqlx.Unrelated;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import static org.apache.kafka.common.utils.Utils.closeQuietly;

// One family only (kafka). The package name, java.sqlx and comments about java.sql.Connection do not count.
class OneVendor {
    void poll(KafkaConsumer<String, String> c, Map<String, String> m) {
        org.apache.kafka.common.TopicPartition tp = null;
    }
}
