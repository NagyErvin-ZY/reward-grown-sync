package dev.rewardlab.syncsoftware.it.postgres;

import dev.rewardlab.syncsoftware.it.model.Canonical;
import dev.rewardlab.syncsoftware.it.model.Row;
import dev.rewardlab.syncsoftware.it.model.SinkFixture;
import dev.rewardlab.syncsoftware.it.model.SourceFixture;
import java.util.ArrayList;
import java.util.List;

/** A Postgres table: an outbox table (source), an append table or an apply table (sink). */
public final class PostgresFixture implements SourceFixture, SinkFixture {

    private enum Form { OUTBOX, APPEND, APPLY }

    private final Form form;
    private final String table;

    private PostgresFixture(Form form, String table) {
        this.form = form;
        this.table = table;
    }

    public static PostgresFixture outbox(String table) {
        return new PostgresFixture(Form.OUTBOX, table);
    }

    public static PostgresFixture append(String table) {
        return new PostgresFixture(Form.APPEND, table);
    }

    public static PostgresFixture apply(String table) {
        return new PostgresFixture(Form.APPLY, table);
    }

    @Override
    public String fromYaml() {
        return "{ postgres: { table: " + table + " } }";
    }

    @Override
    public String toYaml() {
        if (form == Form.APPLY) {
            return "{ postgres: { table: " + table + ", mode: apply, sum: \"$.amount\" } }";
        }
        return "{ postgres: { table: " + table + ", mode: append } }";
    }

    @Override
    public void create() throws Exception {
        if (form == Form.APPLY) {
            PostgresTestClient.createApply(table);
        } else {
            PostgresTestClient.createOutbox(table);
        }
    }

    @Override
    public void seed(List<Row> rows) throws Exception {
        for (Row row : rows) {
            PostgresTestClient.insert(table, row);
        }
    }

    @Override
    public List<String> read(List<Row> rows) throws Exception {
        List<String> lines = new ArrayList<>();
        if (form == Form.APPLY) {
            for (PostgresTestClient.State state : PostgresTestClient.states(table)) {
                lines.add(Canonical.applyLine(state.key(), state.count(), state.sum(), Canonical.body(state.last())));
            }
            return lines;
        }
        for (Row row : PostgresTestClient.rows(table)) {
            lines.add(Canonical.appendLine(row.id(), row.key(), row.body()));
        }
        return lines;
    }

    @Override
    public void drop(String route, List<Row> rows) throws Exception {
        PostgresTestClient.drop(table);
    }
}
