package ru.analystgym.labs.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Доверенный read-only исполнитель. Внешняя диспетчеризация и watchdog находятся вне этого класса. */
public final class SqlQueryExecutor {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DATABASE = "analystgym_labs";
    private static final String JDBC_PREFIX = "jdbc:postgresql://";

    /** Пределы PostgreSQL и максимальная длительность JDBC части операции. */
    public record Deadlines(int statementMs, int lockMs, int executionMs) {
        /** Локальные таймауты должны укладываться в предел реализации. */
        public Deadlines {
            if (lockMs < 1 || statementMs < lockMs || executionMs < statementMs) {
                throw new IllegalArgumentException("Несогласованные сроки исполнения SELECT");
            }
        }
    }

    /** Предел именно этого снимка выдачи или полной проверки. */
    public record Budget(int maxRows, int maxColumns, int maxBytes) {
        /** Принимает положительные пределы общего конфига runtime. */
        public Budget {
            if (maxRows < 1 || maxColumns < 1 || maxBytes < 1) throw new IllegalArgumentException("Неверные пределы SELECT");
        }
    }

    /** Категории ошибки без доверия серверному тексту. */
    public enum Error {
        UNSUPPORTED, HELPER_UNAVAILABLE, TIMEOUT, DATABASE_UNAVAILABLE, OPERATION_REJECTED,
        UNSUPPORTED_RESULT, RESULT_LIMIT, QUERY_ERROR
    }

    /** Доверенная сторона связывает живой backend с активной операцией до исполнения запроса. */
    @FunctionalInterface
    public interface BackendRegistration {
        /** Возвращает false при потере lease, устаревшем поколении или закрытой операции. */
        boolean register(SqlQueryControl.Backend backend) throws InterruptedException;
    }

    /** Безопасная ошибка операции. SQL, DSN, имена ролей и значения строк сюда не передаются. */
    public static final class Failed extends Exception {
        private final Error error;
        private final String sqlState;

        Failed(Error error, String sqlState) {
            super(error.name().toLowerCase(java.util.Locale.ROOT));
            this.error = error;
            this.sqlState = sqlState;
        }

        /** Категория исполнения. */
        public Error error() { return error; }

        /** Код PostgreSQL, если двигатель вернул распознаваемый SQLSTATE. */
        public String sqlState() { return sqlState; }
    }

    private final String jdbcUrl;
    private final SqlParserClient parser;
    private final Deadlines deadlines;

    /** Подключение назначает runtime. Параметры URL не могут переопределить роль и пределы. */
    public SqlQueryExecutor(String jdbcUrl, SqlParserClient parser, Deadlines deadlines) {
        this.jdbcUrl = dedicatedUrl(jdbcUrl);
        this.parser = Objects.requireNonNull(parser);
        this.deadlines = Objects.requireNonNull(deadlines);
    }

    /** Исполняет исходный SELECT только после решения helper и только с ограниченным логином этой схемы. */
    public SqlQueryResult execute(SqlWorkspaces.Login login, SqlFixture fixture, String sql, Budget budget)
            throws Failed, InterruptedException {
        return execute(login, fixture, sql, budget, UUID.randomUUID(), backend -> true);
    }

    /** Исполняет запрос после подтверждения идентичности backend независимой доверенной стороной. */
    public SqlQueryResult execute(SqlWorkspaces.Login login, SqlFixture fixture, String sql, Budget budget,
                                  UUID operationId, BackendRegistration registration) throws Failed, InterruptedException {
        Objects.requireNonNull(operationId);
        Objects.requireNonNull(registration);
        Set<String> relations = fixture.tables().stream().map(SqlFixture.Table::name).collect(Collectors.toUnmodifiableSet());
        switch (parser.check(sql, relations)) {
            case UNSUPPORTED -> throw new Failed(Error.UNSUPPORTED, null);
            case HELPER_UNAVAILABLE -> throw new Failed(Error.HELPER_UNAVAILABLE, null);
            case TIMEOUT -> throw new Failed(Error.TIMEOUT, null);
            case ALLOWED -> { }
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deadlines.executionMs());
        try (var connection = DriverManager.getConnection(jdbcUrl, connectionProperties(login, budget, operationId))) {
            initialize(connection, login.scope(), deadline);
            connection.setNetworkTimeout(Runnable::run, remainingMs(deadline));
            if (!registration.register(SqlQueryControl.identify(connection, login.scope(), operationId))) {
                throw new Failed(Error.OPERATION_REJECTED, null);
            }
            try (var statement = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                statement.setEscapeProcessing(false);
                statement.setFetchSize(1);
                connection.setNetworkTimeout(Runnable::run, remainingMs(deadline));
                try (var result = statement.executeQuery(sql)) {
                    return collect(connection, result, budget, deadline);
                }
            }
        } catch (SQLException error) {
            throw sanitize(error);
        }
    }

    private void initialize(Connection connection, SqlWorkspaces.Scope scope, long deadline) throws SQLException, Failed {
        connection.setNetworkTimeout(Runnable::run, remainingMs(deadline));
        connection.setReadOnly(true);
        connection.setAutoCommit(false);
        try (var statement = connection.createStatement()) {
            statement.execute("SET TRANSACTION READ ONLY");
            statement.execute("SET LOCAL statement_timeout TO " + Math.min(deadlines.statementMs(), remainingMs(deadline)));
            statement.execute("SET LOCAL lock_timeout TO " + Math.min(deadlines.lockMs(), remainingMs(deadline)));
            statement.execute("SET LOCAL standard_conforming_strings TO on");
            // Имя формируется Scope из UUID и epoch. Проверенный текст пользователя сюда не попадает.
            statement.execute("SET LOCAL search_path TO \"" + scope.name() + "\", pg_catalog");
        }
        try (var statement = connection.prepareStatement("""
                SELECT current_database()='analystgym_labs' AND current_user=? AND session_user=current_user
                    AND current_schema()=? AND current_setting('transaction_read_only')='on'
                    AND current_setting('server_version_num')::integer BETWEEN 160000 AND 169999
                """)) {
            statement.setString(1, scope.name());
            statement.setString(2, scope.name());
            try (var result = statement.executeQuery()) {
                if (!result.next() || !result.getBoolean(1)) throw new Failed(Error.DATABASE_UNAVAILABLE, null);
            }
        }
    }

    private SqlQueryResult collect(Connection connection, ResultSet result, Budget budget, long deadline)
            throws SQLException, Failed {
        var metadata = result.getMetaData();
        int width = metadata.getColumnCount();
        if (width > budget.maxColumns()) throw new Failed(Error.RESULT_LIMIT, null);
        var columns = new ArrayList<SqlQueryResult.Column>(width);
        for (int i = 1; i <= width; i++) {
            var type = SqlQueryResult.Type.postgres(metadata.getColumnTypeName(i));
            if (type == null) throw new Failed(Error.UNSUPPORTED_RESULT, null);
            columns.add(new SqlQueryResult.Column(metadata.getColumnLabel(i), type));
        }
        var rows = new ArrayList<List<Object>>();
        long bytes = jsonBytes(new SqlQueryResult(columns, List.of(), false));
        if (bytes > budget.maxBytes()) throw new Failed(Error.RESULT_LIMIT, null);
        while (true) {
            connection.setNetworkTimeout(Runnable::run, remainingMs(deadline));
            if (!result.next()) return new SqlQueryResult(columns, rows, false);
            if (rows.size() == budget.maxRows()) return new SqlQueryResult(columns, rows, true);

            var row = new ArrayList<Object>(width);
            for (int i = 1; i <= width; i++) row.add(cell(result, i, columns.get(i - 1).type()));
            bytes += jsonBytes(row) + (rows.isEmpty() ? 0 : 1);
            if (bytes > budget.maxBytes()) return new SqlQueryResult(columns, rows, true);
            rows.add(row);
        }
    }

    private static Object cell(ResultSet rows, int index, SqlQueryResult.Type type) throws SQLException {
        return switch (type) {
            case INTEGER -> rows.getObject(index, Integer.class);
            case BIGINT -> serialized(rows.getObject(index, Long.class));
            case NUMERIC -> serialized(rows.getObject(index, BigDecimal.class));
            case BOOLEAN -> rows.getObject(index, Boolean.class);
            case DATE -> serialized(rows.getObject(index, LocalDate.class));
            case TIMESTAMP -> serialized(rows.getObject(index, LocalDateTime.class));
            case TEXT, VARCHAR -> rows.getString(index);
        };
    }

    private static String serialized(Object value) { return value == null ? null : value.toString(); }

    private static int jsonBytes(Object value) throws Failed {
        try {
            return JSON.writeValueAsBytes(value).length;
        } catch (JsonProcessingException unexpected) {
            throw new Failed(Error.UNSUPPORTED_RESULT, null);
        }
    }

    private Properties connectionProperties(SqlWorkspaces.Login login, Budget budget, UUID operationId) {
        var properties = new Properties();
        properties.setProperty("user", login.scope().name());
        properties.setProperty("password", login.password());
        properties.setProperty("ApplicationName", SqlQueryControl.applicationName(operationId));
        properties.setProperty("loginTimeout", Long.toString((deadlines.executionMs() + 999L) / 1000L));
        properties.setProperty("connectTimeout", Long.toString((deadlines.executionMs() + 999L) / 1000L));
        properties.setProperty("logServerErrorDetail", "false");
        properties.setProperty("preferQueryMode", "extended");
        // Предел буфера драйвера действует до получения значения в Java, отдельно от JSON-пределов.
        properties.setProperty("maxResultBuffer", Integer.toString(Math.max(64 * 1024, budget.maxBytes())));
        return properties;
    }

    private static int remainingMs(long deadline) throws Failed {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) throw new Failed(Error.TIMEOUT, null);
        return (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos));
    }

    private static Failed sanitize(SQLException error) {
        String rawState = error.getSQLState();
        String state = rawState != null && rawState.matches("[0-9A-Z]{5}") ? rawState : null;
        if ("57014".equals(state) || "55P03".equals(state) || error.getCause() instanceof SocketTimeoutException) {
            return new Failed(Error.TIMEOUT, state);
        }
        if (state == null || state.startsWith("08") || state.startsWith("28") || state.startsWith("53") || state.startsWith("57")) {
            return new Failed(Error.DATABASE_UNAVAILABLE, state);
        }
        return new Failed(Error.QUERY_ERROR, state);
    }

    private static String dedicatedUrl(String jdbcUrl) {
        if (jdbcUrl != null && jdbcUrl.startsWith(JDBC_PREFIX)) {
            try {
                var uri = URI.create(jdbcUrl.substring(5));
                if (uri.getHost() != null && ("/" + DATABASE).equals(uri.getRawPath()) && uri.getUserInfo() == null
                        && uri.getRawQuery() == null && uri.getRawFragment() == null) return jdbcUrl;
            } catch (IllegalArgumentException ignored) {
                // В ошибке не возвращаем конфигурационную строку подключения.
            }
        }
        throw new IllegalArgumentException("Ожидается адрес выделенной учебной базы PostgreSQL без параметров");
    }
}
