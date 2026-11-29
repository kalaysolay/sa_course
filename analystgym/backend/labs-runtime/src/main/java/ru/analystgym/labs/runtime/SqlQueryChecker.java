package ru.analystgym.labs.runtime;

import java.sql.SQLException;
import java.util.Objects;

/** Запускает эталон и учебный SELECT в отдельной чистой checker-схеме. */
public final class SqlQueryChecker {
    private final SqlWorkspaces workspaces;
    private final SqlQueryExecutor executor;

    /** Подключает выделенный PostgreSQL и его защищённый read-only runtime. */
    public SqlQueryChecker(SqlWorkspaces workspaces, SqlQueryExecutor executor) {
        this.workspaces = Objects.requireNonNull(workspaces);
        this.executor = Objects.requireNonNull(executor);
    }

    /** Сравнивает оба полноценных снимка и освобождает checker до выдачи итога. */
    public SqlQueryComparator.Outcome check(SqlWorkspaces.Scope scope, SqlFixture fixture, String reference, String submitted,
                                            CheckOptions options)
            throws SQLException, SqlQueryExecutor.Failed, InterruptedException {
        if (scope.purpose() != SqlWorkspaces.Purpose.CHECKER) throw new IllegalArgumentException("Ожидается контекст проверки SQL");
        var login = workspaces.provision(scope, SqlWorkspaces.Capability.QUERY, fixture);
        try {
            var expected = executor.execute(login, fixture, reference, options.budget());
            if (expected.truncated()) return SqlQueryComparator.Outcome.RESULT_LIMIT;
            var actual = executor.execute(login, fixture, submitted, options.budget());
            return SqlQueryComparator.compare(expected, actual, options.comparison());
        } finally {
            // В том числе при невалидной команде закрытые строки не остаются доступны в рамках этой проверки.
            workspaces.drop(scope);
        }
    }

    /** Общие пределы полного снимка и точные правила одного задания. */
    public record CheckOptions(SqlQueryExecutor.Budget budget, SqlQueryComparator.Options comparison) {
        /** Политику назначают сервер и проверенный авторский документ. */
        public CheckOptions {
            Objects.requireNonNull(budget);
            Objects.requireNonNull(comparison);
        }
    }
}
