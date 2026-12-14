package com.example.glue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import javax.sql.DataSource;

class JdbcLeaks {
    private final DataSource dataSource;
    private Connection shared;

    JdbcLeaks(DataSource dataSource) { this.dataSource = dataSource; }

    // Positive: nothing closes these.
    int leakAll(String sql) throws Exception {
        Connection c = dataSource.getConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery();
        return rs.next() ? 1 : 0;
    }

    // Positive: chained, the Connection and the Statement are never closed.
    String url() throws Exception {
        String u = dataSource.getConnection().getMetaData().getURL();
        Statement st = DriverManager.getConnection(u).createStatement();
        return u + st;
    }

    // Negative: try-with-resources; the ResultSet of a managed statement is closed with it.
    int good(String sql) throws Exception {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ResultSet rs = ps.executeQuery();
            return rs.next() ? 1 : 0;
        }
    }

    // Negative: named as a resource later (Java 9 form).
    void later(String sql) throws Exception {
        Connection c = dataSource.getConnection();
        try (c) {
            c.setAutoCommit(false);
        }
    }

    // Negative: closed in finally.
    void classic(String sql) throws Exception {
        Statement st = null;
        try {
            st = shared.createStatement();
            st.execute(sql);
        } finally {
            if (st != null) {
                st.close();
            }
        }
    }

    // Negative: factories return the resource; the caller owns it.
    Connection open() throws Exception {
        return dataSource.getConnection();
    }

    java.util.function.Supplier<Object> lazy = () -> DriverManager.getConnection("jdbc:x");

    // Negative: stored in a field, the object owns it.
    void init() throws Exception {
        shared = dataSource.getConnection();
    }

    // Negative: a domain getter with the same name, not a JDBC Connection.
    String tenant(Tenant t) {
        return t.getConnection().getName() + t.getConnection().getId();
    }

    // Negative: a method DECLARATION with one of the names.
    public PreparedStatement prepareStatement(String sql) { return null; }
}
