package ru.analystgym.labs.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.analystgym.labs.runtime.SqlFixture.Type.*;
import static ru.analystgym.labs.runtime.SqlQueryComparator.Outcome.*;
import static ru.analystgym.labs.runtime.SqlWorkspaces.Capability.*;
import static ru.analystgym.labs.runtime.SqlWorkspaces.Purpose.*;

/** Настоящие SELECT и Check на выделенном PostgreSQL, без внешнего API или заменителя двигателя. */
@Testcontainers
class SqlQueryIntegrationTest {
    private static final SqlQueryExecutor.Budget FULL = new SqlQueryExecutor.Budget(1000, 32, 262144);

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("analystgym_labs").withUsername("labs_control")
            .withCopyFileToContainer(MountableFile.forClasspathResource("postgres-labs-init.sql"),
                    "/docker-entrypoint-initdb.d/01-labs-access.sql");

    /** Возвращает фактические типы и значения PostgreSQL, сохраняя дубли строк и SQL NULL. */
    @Test
    void selectsWithJoinAndTypedResultAndRejectsUnsupportedCommand() throws Exception {
        var fixtures = fixture();
        var workspaces = workspaces();
        var login = workspaces.provision(scope(WORKSPACE), QUERY, fixtures);
        var executor = executor(new SqlQueryExecutor.Deadlines(2000, 500, 5000));
        try {
            var result = executor.execute(login, fixtures, """
                    SELECT a.id, c.name AS client, a.amount, a.note, a.confirmed
                    FROM applications a INNER JOIN clients c ON a.client_id=c.id
                    WHERE a.id IN (SELECT id FROM applications WHERE confirmed=TRUE)
                    ORDER BY a.id;
                    """, FULL);
            assertThat(result.columns()).extracting(column -> column.type().sqlName())
                    .containsExactly("integer", "text", "numeric", "text", "boolean");
            assertThat(result.columns()).extracting(SqlQueryResult.Column::name)
                    .containsExactly("id", "client", "amount", "note", "confirmed");
            assertThat(result.rows()).containsExactly(Arrays.asList(1, "Анна", "12.50", null, true),
                    Arrays.asList(2, "Анна", "12.500", null, true), List.of(3, "Дина", "5.0", "Пояснение", true));
            assertThat(result.truncated()).isFalse();
            assertThatThrownBy(() -> executor.execute(login, fixtures, "UPDATE applications SET confirmed=FALSE", FULL))
                    .isInstanceOfSatisfying(SqlQueryExecutor.Failed.class,
                            error -> assertThat(error.error()).isEqualTo(SqlQueryExecutor.Error.UNSUPPORTED));
        } finally {
            workspaces.drop(login.scope());
        }
    }

    /** Порядок, имена, типы, точные десятичные значения и число одинаковых строк проверяются независимо. */
    @Test
    void comparesCompleteTypedResultsWithAliasesAndRowMultiplicity() throws Exception {
        var fixture = fixture();
        var workspaces = workspaces();
        var login = workspaces.provision(scope(WORKSPACE), QUERY, fixture);
        var executor = executor(new SqlQueryExecutor.Deadlines(2000, 500, 5000));
        var unordered = new SqlQueryComparator.Options(false, false);
        try {
            var expected = executor.execute(login, fixture,
                    "SELECT status, amount, note FROM applications WHERE confirmed=TRUE ORDER BY id", FULL);
            var reversed = executor.execute(login, fixture, """
                    SELECT status AS state, amount * 1.0 AS total, note
                    FROM applications WHERE id BETWEEN 1 AND 3 ORDER BY id DESC
                    """, FULL);
            assertThat(SqlQueryComparator.compare(expected, reversed, unordered)).isEqualTo(MATCH);
            assertThat(SqlQueryComparator.compare(expected, reversed, new SqlQueryComparator.Options(true, false)))
                    .isEqualTo(DIFFERENT);
            assertThat(SqlQueryComparator.compare(expected, reversed, new SqlQueryComparator.Options(false, true)))
                    .isEqualTo(DIFFERENT);

            var withoutDuplicate = executor.execute(login, fixture,
                    "SELECT DISTINCT status, amount, note FROM applications WHERE confirmed=TRUE", FULL);
            assertThat(SqlQueryComparator.compare(expected, withoutDuplicate, unordered)).isEqualTo(DIFFERENT);
            var withTextNull = executor.execute(login, fixture,
                    "SELECT status, amount, COALESCE(note, 'NULL') FROM applications WHERE confirmed=TRUE", FULL);
            assertThat(SqlQueryComparator.compare(expected, withTextNull, unordered)).isEqualTo(DIFFERENT);
            var integer = executor.execute(login, fixture, "SELECT id FROM applications", FULL);
            var bigint = executor.execute(login, fixture, "SELECT CAST(id AS bigint) AS id FROM applications", FULL);
            assertThat(SqlQueryComparator.compare(integer, bigint, unordered)).isEqualTo(DIFFERENT);

            var limited = executor.execute(login, fixture,
                    "SELECT status, amount, note FROM applications WHERE confirmed=TRUE ORDER BY id",
                    new SqlQueryExecutor.Budget(2, 32, 262144));
            assertThat(limited.rows()).hasSize(2);
            assertThat(SqlQueryComparator.compare(expected, limited, unordered)).isEqualTo(RESULT_LIMIT);

            var bytes = new SqlQueryExecutor.Budget(100, 32, 108);
            var shortResult = executor.execute(login, fixture,
                    "SELECT note FROM applications WHERE note IS NOT NULL UNION ALL SELECT name FROM clients", bytes);
            assertThat(shortResult.truncated()).isTrue();
            assertThat(new ObjectMapper().writeValueAsBytes(shortResult).length).isLessThanOrEqualTo(bytes.maxBytes());
        } finally {
            workspaces.drop(login.scope());
        }
    }

    /** Check исполняет альтернативный запрос на чистой фикстуре и удаляет только собственный контекст. */
    @Test
    void checkerUsesFreshSchemaAndLeavesLearnerDataUntouched() throws Exception {
        var fixture = fixture();
        var workspaces = workspaces();
        var learner = workspaces.provision(scope(WORKSPACE), DATA_CHANGE, fixture);
        var checkScope = scope(CHECKER);
        var executor = executor(new SqlQueryExecutor.Deadlines(2000, 500, 5000));
        try {
            try (var connection = DriverManager.getConnection(DB.getJdbcUrl(), learner.scope().name(), learner.password());
                 var statement = connection.prepareStatement("UPDATE applications SET status=? WHERE id=1")) {
                statement.setString(1, "ИЗМЕНЕНА");
                assertThat(statement.executeUpdate()).isOne();
            }
            var checker = new SqlQueryChecker(workspaces, executor);
            var options = new SqlQueryChecker.CheckOptions(FULL, new SqlQueryComparator.Options(true, true));
            assertThat(checker.check(checkScope, fixture, "SELECT id FROM applications WHERE status='NEW' ORDER BY id",
                    "SELECT id FROM applications WHERE id IN (1, 2) ORDER BY id", options)).isEqualTo(MATCH);
            var ownRows = executor.execute(learner, fixture, "SELECT status FROM applications WHERE id=1", FULL);
            assertThat(ownRows.rows()).containsExactly(List.of("ИЗМЕНЕНА"));
            try (var control = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
                 var statement = control.prepareStatement("SELECT NOT EXISTS (SELECT FROM pg_namespace WHERE nspname=?)")) {
                statement.setString(1, checkScope.name());
                try (var result = statement.executeQuery()) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getBoolean(1)).isTrue();
                }
            }
        } finally {
            workspaces.drop(learner.scope());
        }
    }

    /** Обычная SQL-ошибка скрывает запрос, а конфликт блокировки заканчивается техническим таймаутом. */
    @Test
    void distinguishesLearningErrorAndRealDatabaseTimeout() throws Exception {
        var fixture = fixture();
        var workspaces = workspaces();
        var login = workspaces.provision(scope(WORKSPACE), QUERY, fixture);
        var executor = executor(new SqlQueryExecutor.Deadlines(500, 120, 3000));
        try {
            assertThatThrownBy(() -> executor.execute(login, fixture, "SELECT unknown_column FROM applications", FULL))
                    .isInstanceOfSatisfying(SqlQueryExecutor.Failed.class, error -> {
                        assertThat(error.error()).isEqualTo(SqlQueryExecutor.Error.QUERY_ERROR);
                        assertThat(error.sqlState()).isEqualTo("42703");
                        assertThat(error.getMessage()).doesNotContain("unknown_column", "applications", login.scope().name());
                    });
            try (var control = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
                control.setAutoCommit(false);
                try (var lock = control.createStatement()) {
                    lock.execute("LOCK TABLE \"" + login.scope().name() + "\".applications IN ACCESS EXCLUSIVE MODE");
                    assertThatThrownBy(() -> executor.execute(login, fixture, "SELECT id FROM applications", FULL))
                            .isInstanceOfSatisfying(SqlQueryExecutor.Failed.class,
                                    error -> assertThat(error.error()).isEqualTo(SqlQueryExecutor.Error.TIMEOUT));
                } finally {
                    control.rollback();
                }
            }
            assertThat(executor.execute(login, fixture, "SELECT id FROM applications WHERE id=1", FULL).rows())
                    .containsExactly(List.of(1));
        } finally {
            workspaces.drop(login.scope());
        }
    }

    /** Независимое соединение отменяет настоящий ожидающий SELECT и подтверждает выход соединения. */
    @Test
    void confirmsCancelOfRealBlockedSelect() throws Exception {
        var fixture = fixture();
        var workspaces = workspaces();
        var login = workspaces.provision(scope(WORKSPACE), QUERY, fixture);
        var executor = executor(new SqlQueryExecutor.Deadlines(10000, 10000, 15000));
        var stop = new SqlQueryControl(controlData(), new SqlQueryControl.Limits(1500, 800, 4000, 25));
        var backendSeen = new CompletableFuture<SqlQueryControl.Backend>();
        UUID operation = UUID.randomUUID();
        try (var worker = Executors.newSingleThreadExecutor();
             var blocker = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
            blocker.setAutoCommit(false);
            try (var lock = blocker.createStatement()) {
                lock.execute("LOCK TABLE \"" + login.scope().name() + "\".applications IN ACCESS EXCLUSIVE MODE");
                var future = worker.submit(() -> executor.execute(login, fixture, "SELECT id FROM applications", FULL,
                        operation, backend -> backendSeen.complete(backend)));
                var backend = backendSeen.get(5, TimeUnit.SECONDS);
                assertThat(backend.operationId()).isEqualTo(operation);
                assertThat(backend.scope()).isEqualTo(login.scope());
                awaitLockWait(backend.pid());

                assertThat(stop.stop(backend)).isEqualTo(SqlQueryControl.Outcome.CANCELLED);
                assertThatThrownBy(() -> future.get(3, TimeUnit.SECONDS))
                        .isInstanceOfSatisfying(ExecutionException.class, failed -> {
                            assertThat(failed.getCause()).isInstanceOfSatisfying(SqlQueryExecutor.Failed.class,
                                    error -> assertThat(error.sqlState()).isEqualTo("57014"));
                        });
                assertThat(stop.stop(backend)).isEqualTo(SqlQueryControl.Outcome.ALREADY_GONE);
            } finally {
                blocker.rollback();
            }
        } finally {
            workspaces.drop(login.scope());
        }
    }

    /** При неподтверждённой отмене завершается только точный backend, соседнее подключение продолжает работу. */
    @Test
    void verifiesIdentityBeforeTerminateAndLeavesPeerConnectionAlive() throws Exception {
        var fixtures = fixture();
        var workspaces = workspaces();
        var target = workspaces.provision(scope(WORKSPACE), QUERY, fixtures);
        var peer = workspaces.provision(scope(CHECKER), QUERY, fixtures);
        var stop = new SqlQueryControl(controlData(), new SqlQueryControl.Limits(100, 1000, 3000, 10));
        UUID operation = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(DB.getJdbcUrl(), settings(target, operation));
             var neighbor = DriverManager.getConnection(DB.getJdbcUrl(), settings(peer, UUID.randomUUID()))) {
            var identity = SqlQueryControl.identify(connection, target.scope(), operation);
            var stale = new SqlQueryControl.Backend(target.scope(), UUID.randomUUID(), identity.pid(), identity.roleOid(),
                    identity.backendStartedAt(), identity.postgresStartedAt());
            assertThat(stop.stop(stale)).isEqualTo(SqlQueryControl.Outcome.CONTEXT_MISMATCH);
            var otherEpoch = new SqlWorkspaces.Scope(WORKSPACE, target.scope().id(), target.scope().epoch(), 2);
            assertThat(stop.stop(new SqlQueryControl.Backend(otherEpoch, operation, identity.pid(), identity.roleOid(),
                    identity.backendStartedAt(), identity.postgresStartedAt()))).isEqualTo(SqlQueryControl.Outcome.CONTEXT_MISMATCH);
            assertThat(connection.isValid(1)).isTrue();

            assertThat(stop.stop(identity)).isEqualTo(SqlQueryControl.Outcome.TERMINATED);
            assertThat(connection.isValid(1)).isFalse();
            try (var statement = neighbor.createStatement(); var rows = statement.executeQuery("SELECT COUNT(*) FROM applications")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isEqualTo(4);
            }
        } finally {
            workspaces.drop(target.scope());
            workspaces.drop(peer.scope());
        }
    }

    /** Отказ доверенной регистрации закрывает соединение до запуска учебного SQL. */
    @Test
    void refusesToExecuteWithoutBackendRegistration() throws Exception {
        var fixture = fixture();
        var workspaces = workspaces();
        var login = workspaces.provision(scope(WORKSPACE), QUERY, fixture);
        var executor = executor(new SqlQueryExecutor.Deadlines(2000, 500, 5000));
        var backendSeen = new CompletableFuture<SqlQueryControl.Backend>();
        try {
            assertThatThrownBy(() -> executor.execute(login, fixture, "SELECT unknown_column FROM applications", FULL,
                    UUID.randomUUID(), backend -> {
                        backendSeen.complete(backend);
                        return false;
                    })).isInstanceOfSatisfying(SqlQueryExecutor.Failed.class,
                    failed -> assertThat(failed.error()).isEqualTo(SqlQueryExecutor.Error.OPERATION_REJECTED));
            var stop = new SqlQueryControl(controlData(), new SqlQueryControl.Limits(100, 1000, 3000, 10));
            assertThat(stop.stop(backendSeen.get(1, TimeUnit.SECONDS))).isEqualTo(SqlQueryControl.Outcome.ALREADY_GONE);
        } finally {
            workspaces.drop(login.scope());
        }
    }

    private static Properties settings(SqlWorkspaces.Login login, UUID operation) {
        var settings = new Properties();
        settings.setProperty("user", login.scope().name());
        settings.setProperty("password", login.password());
        settings.setProperty("ApplicationName", SqlQueryControl.applicationName(operation));
        return settings;
    }

    private static void awaitLockWait(int backendPid) throws Exception {
        try (var control = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var statement = control.prepareStatement("SELECT EXISTS (SELECT FROM pg_stat_activity WHERE pid=? AND wait_event_type='Lock')")) {
            statement.setInt(1, backendPid);
            for (int attempt = 0; attempt < 100; attempt++) {
                try (var result = statement.executeQuery()) {
                    if (result.next() && result.getBoolean(1)) return;
                }
                Thread.sleep(20);
            }
            throw new AssertionError("Учебный SELECT не дождался контролируемой блокировки");
        }
    }

    private static SqlQueryExecutor executor(SqlQueryExecutor.Deadlines deadlines) {
        var parser = new SqlParserClient(Duration.ofSeconds(3), 16384, 1024, 32);
        String endpoint = "jdbc:postgresql://" + DB.getHost() + ":" + DB.getMappedPort(5432) + "/" + DB.getDatabaseName();
        return new SqlQueryExecutor(endpoint, parser, deadlines);
    }

    private static SqlWorkspaces workspaces() {
        return new SqlWorkspaces(controlData(), new SqlWorkspaces.Limits(4, 32, 1000, 1048576, 2000, 500, 5000));
    }

    private static PGSimpleDataSource controlData() {
        var data = new PGSimpleDataSource();
        data.setURL(DB.getJdbcUrl());
        data.setUser(DB.getUsername());
        data.setPassword(DB.getPassword());
        data.setConnectTimeout(2);
        return data;
    }

    private static SqlWorkspaces.Scope scope(SqlWorkspaces.Purpose purpose) {
        return new SqlWorkspaces.Scope(purpose, UUID.randomUUID(), 1, 1);
    }

    private static SqlFixture fixture() {
        var columns = List.of(new SqlFixture.Column("id", INTEGER, false), new SqlFixture.Column("client_id", INTEGER, false),
                new SqlFixture.Column("status", TEXT, false), new SqlFixture.Column("amount", NUMERIC, false),
                new SqlFixture.Column("note", TEXT, true), new SqlFixture.Column("confirmed", BOOLEAN, false));
        var applications = new SqlFixture.Table("applications", columns, List.of("id"), List.of(
                Arrays.asList(1, 11, "NEW", new BigDecimal("12.50"), null, true),
                Arrays.asList(2, 11, "NEW", new BigDecimal("12.500"), null, true),
                List.of(3, 12, "APPROVED", new BigDecimal("5.0"), "Пояснение", true),
                Arrays.asList(4, 12, "REJECTED", new BigDecimal("1.0"), null, false)));
        var clients = new SqlFixture.Table("clients", List.of(new SqlFixture.Column("id", INTEGER, false),
                new SqlFixture.Column("name", TEXT, false)), List.of("id"), List.of(List.of(11, "Анна"), List.of(12, "Дина")));
        return new SqlFixture(UUID.randomUUID(), List.of(applications, clients));
    }
}
