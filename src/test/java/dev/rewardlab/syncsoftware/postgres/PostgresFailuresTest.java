package dev.rewardlab.syncsoftware.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class PostgresFailuresTest {

    @Test
    void aDataErrorIsPermanent() {
        assertThat(PostgresFailures.translate(new SQLException("value too long", "22001")).temporary()).isFalse();
    }

    @Test
    void aConstraintErrorIsPermanent() {
        assertThat(PostgresFailures.translate(new SQLException("duplicate key", "23505")).temporary()).isFalse();
    }

    @Test
    void aConnectionErrorIsTemporary() {
        assertThat(PostgresFailures.translate(new SQLException("connection refused", "08001")).temporary()).isTrue();
    }

    @Test
    void anErrorWithoutAStateIsTemporary() {
        assertThat(PostgresFailures.translate(new SQLException("unknown")).temporary()).isTrue();
    }
}
