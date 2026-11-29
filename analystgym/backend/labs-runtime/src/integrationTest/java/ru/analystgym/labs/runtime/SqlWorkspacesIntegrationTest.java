package ru.analystgym.labs.runtime;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.analystgym.labs.runtime.SqlFixture.Type.*;
import static ru.analystgym.labs.runtime.SqlWorkspaces.Capability.*;
import static ru.analystgym.labs.runtime.SqlWorkspaces.Purpose.*;

/** Проверяет ACL, готовую фикстуру, отказ и reset через отдельный настоящий PostgreSQL 16. */
@Testcontainers
class SqlWorkspacesIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("analystgym_labs")
            .withUsername("labs_control")
            .withCopyFileToContainer(MountableFile.forClasspathResource("postgres-labs-init.sql"),
                    "/docker-entrypoint-initdb.d/01-labs-access.sql");

    /** Каждое пространство видит свои данные, сброс сам не останавливает подключённую роль и сохраняет соседнюю. */
    @Test
    void isolatedWorkspaceAndCheckerHaveIndependentResetAndAccess() throws Exception {
        var workspaces = service();
        var seed = fixture("О'Рейли");
        var left = workspaces.provision(scope(WORKSPACE), DATA_CHANGE, seed);
        var right = workspaces.provision(scope(WORKSPACE), CREATE_TABLE, fixture("Максим"));
        var checker = workspaces.provision(scope(CHECKER), QUERY, fixture("Проверка"));
        assertThat(left.scope().name()).startsWith("ws_").endsWith("_e1");
        assertThat(checker.scope().name()).startsWith("ck_").endsWith("_e1");
        assertThat(left.toString()).doesNotContain(left.password());

        try (var control = control(); var reader = learner(right); var reference = learner(checker)) {
            assertAcl(control, left, right, checker);
            try (var learner = learner(left)) {
                assertThat(text(learner, "SELECT client FROM applications WHERE id=101")).isEqualTo("О'Рейли");
                assertThat(text(learner, "SELECT amount::text || ' ' || created_on::text FROM applications WHERE id=101"))
                        .isEqualTo("12.50 2026-11-28");
                assertThat(flag(learner, "SELECT note IS NULL FROM applications WHERE id=101")).isTrue();
                try (var statement = learner.prepareStatement("UPDATE applications SET client=? WHERE id=101")) {
                    statement.setString(1, "Исправленное имя");
                    assertThat(statement.executeUpdate()).isOne();
                }
                assertThatThrownBy(() -> workspaces.reset(left.scope(), seed))
                        .isInstanceOf(SqlWorkspaces.Refused.class).hasMessage("workspace_active");
                assertThat(text(learner, "SELECT client FROM applications WHERE id=101")).isEqualTo("Исправленное имя");
            }

            var reset = workspaces.reset(left.scope(), seed);
            assertThat(reset.scope().epoch()).isEqualTo(2);
            assertThat(reset.scope().resourceEpoch()).isEqualTo(left.scope().resourceEpoch());
            assertThat(reset.password()).isNotEqualTo(left.password());
            assertThat(exists(control, "pg_namespace", "nspname", left.scope().name())).isFalse();
            assertThat(exists(control, "pg_roles", "rolname", left.scope().name())).isFalse();
            assertThat(text(reader, "SELECT client FROM applications WHERE id=101")).isEqualTo("Максим");
            assertThat(text(reference, "SELECT client FROM applications WHERE id=101")).isEqualTo("Проверка");
            try (var restarted = learner(reset)) {
                assertThat(text(restarted, "SELECT client FROM applications WHERE id=101")).isEqualTo("О'Рейли");
            }
            workspaces.drop(reset.scope());
            workspaces.drop(reset.scope());
            assertThat(exists(control, "pg_namespace", "nspname", reset.scope().name())).isFalse();
            assertThat(exists(control, "pg_roles", "rolname", reset.scope().name())).isFalse();
        }
        workspaces.drop(right.scope());
        workspaces.drop(checker.scope());
    }

    /** Ошибка при заполнении откатывает схемы и роли вместе с данными, ошибочная версия не очищает чужой контекст. */
    @Test
    void invalidFixtureAndStaleResourceEpochCannotLeaveOrDeleteWorkspace() throws Exception {
        var workspaces = service();
        var scope = scope(WORKSPACE);
        var fixture = fixture("Валидная строка");
        var table = fixture.tables().getFirst();
        var duplicate = new SqlFixture(UUID.randomUUID(), List.of(new SqlFixture.Table(table.name(), table.columns(),
                table.primaryKey(), List.of(table.rows().getFirst(), table.rows().getFirst()))));
        assertThatThrownBy(() -> workspaces.provision(scope, QUERY, duplicate)).isInstanceOf(SQLException.class);
        try (var control = control()) {
            assertThat(exists(control, "pg_namespace", "nspname", scope.name())).isFalse();
            assertThat(exists(control, "pg_roles", "rolname", scope.name())).isFalse();
            var existing = workspaces.provision(scope, QUERY, fixture);
            var stale = new SqlWorkspaces.Scope(WORKSPACE, scope.id(), scope.epoch(), scope.resourceEpoch() + 1);
            assertThatThrownBy(() -> workspaces.drop(stale)).isInstanceOf(SqlWorkspaces.Refused.class)
                    .hasMessage("workspace_identity_mismatch");
            try (var learner = learner(existing)) {
                assertThat(text(learner, "SELECT client FROM applications WHERE id=101")).isEqualTo("Валидная строка");
            }
        }
        workspaces.drop(scope);
    }

    /** Имя базы и роль контроля сами по себе не разрешают операции без серверного маркера. */
    @Test
    void refusesMissingControlMarkerBeforeCreatingRoles() throws Exception {
        var scope = scope(WORKSPACE);
        try (var control = control(); var statement = control.createStatement()) {
            statement.execute("ALTER SCHEMA labs_control_guard RENAME TO temporary_guard_check");
            try {
                assertThatThrownBy(() -> service().provision(scope, QUERY, fixture("Данные проверки")))
                        .isInstanceOf(SqlWorkspaces.Refused.class).hasMessage("not_dedicated_postgres_labs");
                assertThat(exists(control, "pg_roles", "rolname", scope.name())).isFalse();
            } finally {
                statement.execute("ALTER SCHEMA temporary_guard_check RENAME TO labs_control_guard");
            }
        }
    }

    private static void assertAcl(Connection control, SqlWorkspaces.Login left, SqlWorkspaces.Login right,
                                  SqlWorkspaces.Login checker) throws SQLException {
        String leftName = left.scope().name();
        String rightName = right.scope().name();
        String checkName = checker.scope().name();
        assertThat(flag(control, "SELECT has_schema_privilege(?, ?, 'USAGE')", leftName, leftName)).isTrue();
        assertThat(flag(control, "SELECT has_schema_privilege(?, ?, 'USAGE')", leftName, rightName)).isFalse();
        assertThat(flag(control, "SELECT has_schema_privilege(?, ?, 'USAGE')", leftName, checkName)).isFalse();
        assertThat(flag(control, "SELECT has_schema_privilege(?, ?, 'USAGE')", checkName, leftName)).isFalse();
        assertThat(flag(control, "SELECT has_schema_privilege(?, 'labs_control_guard', 'USAGE')", leftName)).isFalse();
        assertThat(flag(control, "SELECT has_schema_privilege(?, 'public', 'CREATE')", leftName)).isFalse();
        assertThat(flag(control, "SELECT has_schema_privilege(?, ?, 'CREATE')", leftName, leftName)).isFalse();
        assertThat(flag(control, "SELECT has_schema_privilege(?, ?, 'CREATE')", rightName, rightName)).isTrue();
        assertThat(flag(control, "SELECT has_database_privilege(?, 'analystgym_labs', 'CONNECT')", leftName)).isTrue();
        assertThat(flag(control, "SELECT has_database_privilege(?, 'analystgym_labs', 'TEMP')", leftName)).isFalse();
        assertThat(flag(control, "SELECT has_database_privilege(?, 'postgres', 'CONNECT')", leftName)).isFalse();
        assertThat(flag(control, "SELECT has_table_privilege(?, ?, 'UPDATE')", leftName, leftName + ".applications")).isTrue();
        assertThat(flag(control, "SELECT has_table_privilege(?, ?, 'UPDATE')", checkName, checkName + ".applications")).isFalse();
        assertThat(flag(control, """
                SELECT NOT rolsuper AND NOT rolcreatedb AND NOT rolcreaterole AND NOT rolinherit
                    AND NOT rolreplication AND NOT rolbypassrls AND rolcanlogin AND rolconnlimit=1
                FROM pg_roles WHERE rolname=?
                """, leftName)).isTrue();
    }

    private static SqlWorkspaces service() {
        var dataSource = new PGSimpleDataSource();
        dataSource.setURL(DB.getJdbcUrl());
        dataSource.setUser(DB.getUsername());
        dataSource.setPassword(DB.getPassword());
        return new SqlWorkspaces(dataSource, new SqlWorkspaces.Limits(4, 32, 1000, 1048576, 2000, 500, 5000));
    }

    private static SqlWorkspaces.Scope scope(SqlWorkspaces.Purpose purpose) {
        return new SqlWorkspaces.Scope(purpose, UUID.randomUUID(), 1, 1);
    }

    private static SqlFixture fixture(String client) {
        var columns = List.of(new SqlFixture.Column("id", INTEGER, false), new SqlFixture.Column("client", TEXT, false),
                new SqlFixture.Column("amount", NUMERIC, false), new SqlFixture.Column("created_on", DATE, false),
                new SqlFixture.Column("confirmed", BOOLEAN, false), new SqlFixture.Column("note", TEXT, true));
        var row = Arrays.<Object>asList(101, client, new BigDecimal("12.50"), LocalDate.of(2026, 11, 28), true, null);
        return new SqlFixture(UUID.randomUUID(), List.of(new SqlFixture.Table("applications", columns, List.of("id"), List.of(row))));
    }

    private static Connection learner(SqlWorkspaces.Login login) throws SQLException {
        return DriverManager.getConnection(DB.getJdbcUrl(), login.scope().name(), login.password());
    }

    private static Connection control() throws SQLException {
        return DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
    }

    private static boolean exists(Connection connection, String table, String column, String value) throws SQLException {
        return flag(connection, "SELECT EXISTS (SELECT FROM pg_catalog." + table + " WHERE " + column + "=?)", value);
    }

    private static boolean flag(Connection connection, String sql, String... values) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) query.setString(i + 1, values[i]);
            try (var result = query.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getBoolean(1);
            }
        }
    }

    private static String text(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var result = statement.executeQuery(sql)) {
            assertThat(result.next()).isTrue();
            return result.getString(1);
        }
    }
}
