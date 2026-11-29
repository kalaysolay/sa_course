package ru.analystgym.labs.runtime;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;

/** Создаёт только зарегистрированные схемы и роли в отдельном учебном PostgreSQL. */
public final class SqlWorkspaces {
    private static final String DATABASE = "analystgym_labs";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Независимые пространства ученика и проверки. */
    public enum Purpose { WORKSPACE, CHECKER }

    /** Привилегии роли определяет серверный профиль задания. */
    public enum Capability { QUERY, DATA_CHANGE, CREATE_TABLE }

    /** Контекст назначения с двумя независимыми поколениями. */
    public record Scope(Purpose purpose, UUID id, long epoch, long resourceEpoch) {
        /** Контроллер получает поколения из сохранённого состояния приложения. */
        public Scope {
            Objects.requireNonNull(purpose);
            Objects.requireNonNull(id);
            if (epoch < 1 || resourceEpoch < 1) throw new IllegalArgumentException("Ожидаются положительные поколения SQL");
        }

        /** Стабильное имя схемы и роли для одного поколения. */
        public String name() {
            return (purpose == Purpose.WORKSPACE ? "ws_" : "ck_") + id.toString().replace("-", "") + "_e" + epoch;
        }

        Scope next() {
            return new Scope(purpose, id, Math.addExact(epoch, 1), resourceEpoch);
        }

        String lockKey() {
            return "analystgym:sql:" + purpose + ":" + id;
        }
    }

    /** Данные доверенного подключения внутри runtime. Класс не используется как HTTP DTO. */
    public static final class Login {
        private final Scope scope;
        private final String password;

        private Login(Scope scope, String password) {
            this.scope = scope;
            this.password = password;
        }

        /** Подтверждённая схема, роль и поколения. */
        public Scope scope() { return scope; }

        /** Одноразово выдаваемый секрет для доверенного исполнителя. */
        public String password() { return password; }

        /** Публичное представление для локальной диагностики без credentials. */
        @Override
        public String toString() { return "SQL workspace " + scope.name(); }
    }

    /** Пределы фикстуры и PostgreSQL предоставляются общим конфигом runtime. */
    public record Limits(int maxTables, int maxColumnsPerTable, int maxSeedRows, int maxFixtureBytes,
                         int statementTimeoutMs, int lockTimeoutMs, int networkTimeoutMs) {
        /** Отклоняет несовместимую конфигурацию до запуска SQL. */
        public Limits {
            if (maxTables < 1 || maxColumnsPerTable < 1 || maxSeedRows < 1 || maxFixtureBytes < 1
                    || lockTimeoutMs < 1 || statementTimeoutMs < lockTimeoutMs || networkTimeoutMs < statementTimeoutMs) {
                throw new IllegalArgumentException("Несогласованные пределы SQL-изоляции");
            }
        }
    }

    private final DataSource control;
    private final Limits limits;

    /** Принимает только служебный DataSource postgres-labs, заданный конфигурацией. */
    public SqlWorkspaces(DataSource control, Limits limits) {
        this.control = Objects.requireNonNull(control);
        this.limits = Objects.requireNonNull(limits);
    }

    /** Создаёт схему, учебную роль и типизированные таблицы в одной транзакции. */
    public Login provision(Scope scope, Capability capability, SqlFixture fixture) throws SQLException {
        Objects.requireNonNull(capability);
        return inScope(scope, connection -> {
            validateFixture(connection, fixture);
            if (registration(connection, scope, false) != null) throw failure("workspace_already_exists");
            var login = create(connection, scope, capability, fixture);
            connection.commit();
            return login;
        });
    }

    /** Удаляет только свою предыдущую схему и создаёт чистую среду с тем же профилем и фикстурой. */
    public Login reset(Scope previous, SqlFixture fixture) throws SQLException {
        Scope next = previous.next();
        return inScope(previous, connection -> {
            var old = registration(connection, previous, true);
            if (!old.fixtureRevision().equals(fixture.revisionId())) throw failure("workspace_fixture_mismatch");
            validateFixture(connection, fixture);
            if (registration(connection, next, false) != null) throw failure("workspace_already_exists");
            freeze(connection, previous);
            remove(connection, previous);
            var login = create(connection, next, old.capability(), fixture);
            connection.commit();
            return login;
        });
    }

    /** Удаляет зарегистрированные объекты после остановки всех соединений удаляемой роли. */
    public void drop(Scope scope) throws SQLException {
        inScope(scope, connection -> {
            if (registration(connection, scope, false) != null) {
                freeze(connection, scope);
                remove(connection, scope);
            }
            connection.commit();
            return null;
        });
    }

    private Login create(Connection connection, Scope scope, Capability capability, SqlFixture fixture) throws SQLException {
        String name = identifier(scope.name());
        byte[] entropy = new byte[32];
        RANDOM.nextBytes(entropy);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        try (var statement = connection.createStatement()) {
            // Служебное соединение и его пароли не попадают в журнал SQL и пользовательские исключения.
            statement.execute("SET LOCAL log_statement = 'none'");
            statement.execute("SET LOCAL log_min_error_statement = 'panic'");
            statement.execute("SET LOCAL password_encryption = 'scram-sha-256'");
            statement.execute("CREATE ROLE " + name + " LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT"
                    + " NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 1 PASSWORD '" + password + "'");
            statement.execute("CREATE SCHEMA " + name + " AUTHORIZATION CURRENT_USER");
            statement.execute("GRANT CONNECT ON DATABASE " + DATABASE + " TO " + name);
            statement.execute("GRANT USAGE ON SCHEMA " + name + " TO " + name);
            if (capability == Capability.CREATE_TABLE) statement.execute("GRANT CREATE ON SCHEMA " + name + " TO " + name);
            String prefix = "ALTER ROLE " + name + " IN DATABASE " + DATABASE + " SET ";
            statement.execute(prefix + "search_path TO " + name + ", pg_catalog");
            statement.execute(prefix + "statement_timeout TO " + limits.statementTimeoutMs());
            statement.execute(prefix + "lock_timeout TO " + limits.lockTimeoutMs());
        }

        for (var table : fixture.tables()) seed(connection, name, table, capability);
        try (var statement = connection.prepareStatement("""
                INSERT INTO labs_control_guard.workspaces(name, resource_epoch, fixture_revision, capability, role_oid, schema_oid)
                SELECT ?,?,?,?,r.oid,n.oid FROM pg_catalog.pg_roles r CROSS JOIN pg_catalog.pg_namespace n
                WHERE r.rolname=? AND n.nspname=?
                """)) {
            statement.setString(1, scope.name());
            statement.setLong(2, scope.resourceEpoch());
            statement.setObject(3, fixture.revisionId());
            statement.setString(4, capability.name());
            statement.setString(5, scope.name());
            statement.setString(6, scope.name());
            if (statement.executeUpdate() != 1) throw failure("workspace_registry_error");
        }
        return new Login(scope, password);
    }

    private void seed(Connection connection, String schema, SqlFixture.Table table, Capability capability) throws SQLException {
        String target = schema + "." + identifier(table.name());
        String columns = table.columns().stream().map(column -> identifier(column.name()) + " " + column.type().name()
                + (column.nullable() ? "" : " NOT NULL")).collect(Collectors.joining(", "));
        String primaryKey = table.primaryKey().isEmpty() ? "" : ", PRIMARY KEY ("
                + table.primaryKey().stream().map(SqlWorkspaces::identifier).collect(Collectors.joining(", ")) + ")";
        try (var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE " + target + " (" + columns + primaryKey + ")");
            String grants = switch (capability) {
                case QUERY -> "SELECT";
                case DATA_CHANGE -> "SELECT, INSERT, UPDATE, DELETE";
                case CREATE_TABLE -> "SELECT, REFERENCES";
            };
            statement.execute("GRANT " + grants + " ON TABLE " + target + " TO " + schema);
        }
        if (table.rows().isEmpty()) return;
        String values = String.join(", ", java.util.Collections.nCopies(table.columns().size(), "?"));
        try (var statement = connection.prepareStatement("INSERT INTO " + target + " VALUES (" + values + ")")) {
            for (List<Object> row : table.rows()) {
                for (int i = 0; i < row.size(); i++) statement.setObject(i + 1, row.get(i), table.columns().get(i).type().jdbcType);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void validateFixture(Connection connection, SqlFixture fixture) throws SQLException {
        var reserved = new HashSet<String>();
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT word FROM pg_catalog.pg_get_keywords() WHERE catcode='R'")) {
            while (result.next()) reserved.add(result.getString(1));
        }
        fixture.validate(limits, reserved);
    }

    private Registration registration(Connection connection, Scope scope, boolean required) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT w.resource_epoch,w.fixture_revision,w.capability,r.oid IS NOT NULL,n.oid IS NOT NULL
                FROM labs_control_guard.workspaces w
                LEFT JOIN pg_catalog.pg_roles r ON r.oid=w.role_oid AND r.rolname=w.name
                LEFT JOIN pg_catalog.pg_namespace n ON n.oid=w.schema_oid AND n.nspname=w.name
                    AND n.nspowner=(SELECT oid FROM pg_catalog.pg_roles WHERE rolname=current_user)
                WHERE w.name=?
                """)) {
            statement.setString(1, scope.name());
            try (var result = statement.executeQuery()) {
                if (!result.next()) {
                    if (required) throw failure("workspace_unknown");
                    return null;
                }
                if (result.getLong(1) != scope.resourceEpoch() || !result.getBoolean(4) || !result.getBoolean(5)) {
                    throw failure("workspace_identity_mismatch");
                }
                return new Registration(result.getObject(2, UUID.class), Capability.valueOf(result.getString(3)));
            }
        }
    }

    private void freeze(Connection connection, Scope scope) throws SQLException {
        String name = identifier(scope.name());
        try (var statement = connection.createStatement()) {
            statement.execute("ALTER ROLE " + name + " NOLOGIN");
            statement.execute("REVOKE CONNECT ON DATABASE " + DATABASE + " FROM " + name);
        }
        // Между проверкой остановки и удалением исполнитель уже обязан закрыть приём новых соединений.
        connection.commit();
        settings(connection);
        try (var statement = connection.prepareStatement("SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_stat_activity WHERE usename=?)")) {
            statement.setString(1, scope.name());
            try (var result = statement.executeQuery()) {
                result.next();
                if (result.getBoolean(1)) throw failure("workspace_active");
            }
        }
    }

    private static void remove(Connection connection, Scope scope) throws SQLException {
        String name = identifier(scope.name());
        try (var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA " + name + " CASCADE");
            statement.execute("DROP ROLE " + name);
        }
        try (var statement = connection.prepareStatement("DELETE FROM labs_control_guard.workspaces WHERE name=?")) {
            statement.setString(1, scope.name());
            statement.executeUpdate();
        }
    }

    private <T> T inScope(Scope scope, SqlAction<T> action) throws SQLException {
        Objects.requireNonNull(scope);
        try (var connection = control.getConnection()) {
            connection.setNetworkTimeout(Runnable::run, limits.networkTimeoutMs());
            connection.setAutoCommit(false);
            settings(connection);
            ensureDedicated(connection);
            if (!advisory(connection, "pg_try_advisory_lock", scope)) throw failure("workspace_busy");
            try {
                return action.run(connection);
            } finally {
                // Сессионная блокировка переживает подтверждение NOLOGIN и снимается даже при ошибке.
                connection.rollback();
                advisory(connection, "pg_advisory_unlock", scope);
                connection.rollback();
            }
        } catch (Refused refused) {
            throw refused;
        } catch (SQLException error) {
            throw new SQLException("Не удалось изменить учебную среду PostgreSQL", error.getSQLState());
        }
    }

    private void settings(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("SET LOCAL statement_timeout TO " + limits.statementTimeoutMs());
            statement.execute("SET LOCAL lock_timeout TO " + limits.lockTimeoutMs());
            statement.execute("SET LOCAL search_path TO pg_catalog");
        }
    }

    static void ensureDedicated(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("""
                     SELECT current_database() = 'analystgym_labs' AND current_user = 'labs_control'
                         AND current_setting('server_version_num')::integer BETWEEN 160000 AND 169999
                         AND NOT EXISTS (SELECT FROM pg_catalog.pg_database
                             WHERE datname NOT IN ('analystgym_labs','postgres','template0','template1'))
                         AND EXISTS (SELECT FROM pg_catalog.pg_namespace n JOIN pg_catalog.pg_roles r ON r.oid=n.nspowner
                             WHERE n.nspname='labs_control_guard' AND r.rolname=current_user)
                         AND EXISTS (SELECT FROM labs_control_guard.configuration WHERE singleton AND version=1)
                     """)) {
            if (!result.next() || !result.getBoolean(1)) throw failure("not_dedicated_postgres_labs");
        } catch (SQLException error) {
            throw failure("not_dedicated_postgres_labs");
        }
    }

    private static boolean advisory(Connection connection, String function, Scope scope) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT pg_catalog." + function + "(pg_catalog.hashtextextended(?,0))")) {
            statement.setString(1, scope.lockKey());
            try (var result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static String identifier(String validated) { return '"' + validated + '"'; }

    private static Refused failure(String code) { return new Refused(code); }

    /** Контролируемый отказ без адреса сервера, SQL и credentials. */
    public static final class Refused extends SQLException {
        private Refused(String code) { super(code); }
    }

    private record Registration(UUID fixtureRevision, Capability capability) { }

    @FunctionalInterface
    private interface SqlAction<T> { T run(Connection connection) throws SQLException; }
}
