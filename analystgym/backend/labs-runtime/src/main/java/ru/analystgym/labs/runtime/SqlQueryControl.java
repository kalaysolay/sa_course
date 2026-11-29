package ru.analystgym.labs.runtime;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;

/** Подтверждает остановку конкретного backend через отдельное служебное соединение. */
public final class SqlQueryControl {
    private static final String MATCH = """
            FROM pg_catalog.pg_stat_activity a
            JOIN labs_control_guard.workspaces w ON w.role_oid=a.usesysid AND w.name=a.usename
            JOIN pg_catalog.pg_roles r ON r.oid=w.role_oid AND r.rolname=w.name AND NOT r.rolsuper
            JOIN pg_catalog.pg_namespace n ON n.oid=w.schema_oid AND n.nspname=w.name
            WHERE a.pid=? AND a.backend_start=? AND a.application_name=? AND a.datname='analystgym_labs'
                AND a.backend_type='client backend' AND w.name=? AND w.resource_epoch=?
                AND w.role_oid=?::oid AND pg_catalog.pg_postmaster_start_time()=? AND n.nspowner=current_user::regrole
                AND a.pid<>pg_catalog.pg_backend_pid()
            """;

    /** Снимок идентичности backend, получаемый только в доверенном исполнителе до SQL-команды. */
    public record Backend(SqlWorkspaces.Scope scope, UUID operationId, int pid, long roleOid,
                          Instant backendStartedAt, Instant postgresStartedAt) {
        /** Идентификаторы назначения обязательны для любого сигнала. */
        public Backend {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(operationId);
            Objects.requireNonNull(backendStartedAt);
            Objects.requireNonNull(postgresStartedAt);
            if (pid < 1 || roleOid < 1 || roleOid > 0xffffffffL) throw new IllegalArgumentException("Некорректный backend SQL");
        }
    }

    /** Бюджет cancel, его ожидания, terminate и контрольных чтений. */
    public record Limits(int cancelGraceMs, int terminateMs, int totalMs, int pollMs) {
        /** Оставляет место в бюджете для подключения и подтверждения остановки. */
        public Limits {
            if (cancelGraceMs < 1 || terminateMs < 1 || totalMs <= (long) cancelGraceMs + terminateMs
                    || pollMs < 1 || pollMs > cancelGraceMs) throw new IllegalArgumentException("Несогласованные сроки stop SQL");
        }
    }

    /** NOT_CONFIRMED и CONTEXT_MISMATCH требуют удержать резерв операции. */
    public enum Outcome { ALREADY_GONE, CANCELLED, TERMINATED, NOT_CONFIRMED, CONTEXT_MISMATCH }

    private enum State { PRESENT, ABSENT, MISMATCH }

    private final DataSource control;
    private final Limits limits;

    /** Получает выделенный административный DataSource postgres-labs с ограниченным временем подключения. */
    public SqlQueryControl(DataSource control, Limits limits) {
        this.control = Objects.requireNonNull(control);
        this.limits = Objects.requireNonNull(limits);
    }

    /** Посылает cancel, при необходимости terminate, и требует отдельного подтверждения отсутствия backend. */
    public Outcome stop(Backend target) throws InterruptedException {
        Objects.requireNonNull(target);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.totalMs());
        var action = new FutureTask<>(() -> stopWithControlConnection(target, deadline));
        Thread.ofVirtual().start(action);
        try {
            return action.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException | ExecutionException unavailable) {
            return Outcome.NOT_CONFIRMED;
        } finally {
            if (!action.isDone()) action.cancel(true);
        }
    }

    static String applicationName(UUID operationId) { return "analystgym_sql_" + operationId.toString().replace("-", ""); }

    static Backend identify(Connection connection, SqlWorkspaces.Scope scope, UUID operationId) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT pid,usesysid,backend_start,pg_catalog.pg_postmaster_start_time()
                FROM pg_catalog.pg_stat_activity
                WHERE pid=pg_catalog.pg_backend_pid() AND usename=? AND datname='analystgym_labs'
                    AND application_name=? AND backend_type='client backend'
                """)) {
            statement.setString(1, scope.name());
            statement.setString(2, applicationName(operationId));
            try (var row = statement.executeQuery()) {
                if (!row.next()) throw new SQLException("SQL backend identity unavailable");
                return new Backend(scope, operationId, row.getInt(1), row.getLong(2), instant(row, 3), instant(row, 4));
            }
        }
    }

    private Outcome stopWithControlConnection(Backend target, long deadline) throws InterruptedException {
        try (var connection = control.getConnection()) {
            networkBudget(connection, deadline);
            if (!connection.getAutoCommit()) return Outcome.NOT_CONFIRMED;
            SqlWorkspaces.ensureDedicated(connection);
            var original = state(connection, target, deadline);
            if (original == State.MISMATCH) return Outcome.CONTEXT_MISMATCH;
            if (original == State.ABSENT) return Outcome.ALREADY_GONE;

            boolean cancelled = signal(connection, target, deadline, 0);
            long grace = Math.min(deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.cancelGraceMs()));
            do {
                var current = state(connection, target, deadline);
                if (current == State.MISMATCH) return Outcome.CONTEXT_MISMATCH;
                if (current == State.ABSENT) return cancelled ? Outcome.CANCELLED : Outcome.ALREADY_GONE;
                long remaining = grace - System.nanoTime();
                if (remaining <= 0) break;
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(limits.pollMs())));
            } while (true);

            int terminationBudget = Math.min(limits.terminateMs(), networkBudget(connection, deadline) - 1);
            if (terminationBudget < 1) return Outcome.NOT_CONFIRMED;
            boolean terminated = signal(connection, target, deadline, terminationBudget);
            return switch (state(connection, target, deadline)) {
                case PRESENT -> Outcome.NOT_CONFIRMED;
                case MISMATCH -> Outcome.CONTEXT_MISMATCH;
                case ABSENT -> terminated ? Outcome.TERMINATED : Outcome.ALREADY_GONE;
            };
        } catch (SqlWorkspaces.Refused invalidDatabase) {
            return Outcome.CONTEXT_MISMATCH;
        } catch (SQLException unavailable) {
            return Outcome.NOT_CONFIRMED;
        }
    }

    private static State state(Connection connection, Backend target, long deadline) throws SQLException, InterruptedException {
        networkBudget(connection, deadline);
        try (var statement = connection.prepareStatement("""
                SELECT EXISTS (
                    SELECT FROM labs_control_guard.workspaces w
                    JOIN pg_catalog.pg_roles r ON r.oid=w.role_oid AND r.rolname=w.name AND NOT r.rolsuper
                    JOIN pg_catalog.pg_namespace n ON n.oid=w.schema_oid AND n.nspname=w.name
                    WHERE w.name=? AND w.resource_epoch=? AND w.role_oid=?::oid
                        AND pg_catalog.pg_postmaster_start_time()=? AND n.nspowner=current_user::regrole
                ), EXISTS (SELECT 1
                """ + MATCH + "), EXISTS (SELECT FROM pg_catalog.pg_stat_activity WHERE pid=?)")) {
            statement.setString(1, target.scope().name());
            statement.setLong(2, target.scope().resourceEpoch());
            statement.setLong(3, target.roleOid());
            statement.setObject(4, timestamp(target.postgresStartedAt()));
            bindTarget(statement, 5, target);
            statement.setInt(12, target.pid());
            try (var result = statement.executeQuery()) {
                if (!result.next() || !result.getBoolean(1)) return State.MISMATCH;
                if (result.getBoolean(2)) return State.PRESENT;
                return result.getBoolean(3) ? State.MISMATCH : State.ABSENT;
            }
        }
    }

    private static boolean signal(Connection connection, Backend target, long deadline, int terminateBudget)
            throws SQLException, InterruptedException {
        networkBudget(connection, deadline);
        var invoke = terminateBudget > 0 ? "SELECT pg_catalog.pg_terminate_backend(a.pid,?) " : "SELECT pg_catalog.pg_cancel_backend(a.pid) ";
        try (var statement = connection.prepareStatement(invoke + MATCH)) {
            int first = 1;
            if (terminateBudget > 0) statement.setLong(first++, terminateBudget);
            bindTarget(statement, first, target);
            try (var result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static void bindTarget(PreparedStatement statement, int start, Backend target) throws SQLException {
        statement.setInt(start, target.pid());
        statement.setObject(start + 1, timestamp(target.backendStartedAt()));
        statement.setString(start + 2, applicationName(target.operationId()));
        statement.setString(start + 3, target.scope().name());
        statement.setLong(start + 4, target.scope().resourceEpoch());
        statement.setLong(start + 5, target.roleOid());
        statement.setObject(start + 6, timestamp(target.postgresStartedAt()));
    }

    private static int networkBudget(Connection connection, long deadline) throws SQLException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new SQLException("SQL control deadline");
        int timeout = (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining));
        connection.setNetworkTimeout(Runnable::run, timeout);
        return timeout;
    }

    private static OffsetDateTime timestamp(Instant time) { return time.atOffset(ZoneOffset.UTC); }

    private static Instant instant(java.sql.ResultSet row, int column) throws SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }
}
