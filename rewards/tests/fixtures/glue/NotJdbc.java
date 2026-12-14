package com.example.glue;

// Negative: no JDBC type in this file, so prepareStatement is another library's method.
class NotJdbc {
    void run(Session session) {
        Object stmt = session.prepareStatement("select 1");
        Object rs = session.executeQuery("select 1");
    }
}
