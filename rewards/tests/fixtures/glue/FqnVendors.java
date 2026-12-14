package com.example.glue;

import com.couchbase.client.java.*;

// couchbase by wildcard import (line 3), kafka by a fully qualified name (line 9): 1 point at line 9.
class FqnVendors {
    String note = "org.apache.kafka is only text in a string";
    void run(Cluster cluster) {
        org.apache.kafka.clients.admin.Admin admin = null;
    }
}
