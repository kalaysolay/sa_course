package ru.analystgym.labs.runtime;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Сравнение результата с эталоном по данным и типам, независимо от формулировки запроса. */
public final class SqlQueryComparator {
    private SqlQueryComparator() { }

    /** Типы проверяются всегда. Алиасы и порядок строк зависят от задания. */
    public record Options(boolean ordered, boolean requireColumnNames) { }

    /** Границы результата нельзя считать содержательным несовпадением. */
    public enum Outcome { MATCH, DIFFERENT, RESULT_LIMIT }

    /** Сравнивает точные типизированные строки с сохранением их кратности и положения SQL NULL. */
    public static Outcome compare(SqlQueryResult expected, SqlQueryResult received, Options options) {
        if (expected.truncated() || received.truncated()) return Outcome.RESULT_LIMIT;
        if (!compatibleColumns(expected.columns(), received.columns(), options.requireColumnNames())
                || expected.rows().size() != received.rows().size()) return Outcome.DIFFERENT;

        var left = canonicalRows(expected);
        var right = canonicalRows(received);
        boolean same = options.ordered() ? left.equals(right) : frequencies(left).equals(frequencies(right));
        return same ? Outcome.MATCH : Outcome.DIFFERENT;
    }

    private static boolean compatibleColumns(List<SqlQueryResult.Column> expected, List<SqlQueryResult.Column> actual,
                                             boolean requireNames) {
        if (expected.size() != actual.size()) return false;
        for (int i = 0; i < expected.size(); i++) {
            var left = expected.get(i);
            var right = actual.get(i);
            if (left.type() != right.type() || requireNames && !left.name().equals(right.name())) return false;
        }
        return true;
    }

    private static List<List<Object>> canonicalRows(SqlQueryResult result) {
        var rows = new ArrayList<List<Object>>(result.rows().size());
        for (var row : result.rows()) {
            var canonical = new ArrayList<>(row);
            for (int i = 0; i < row.size(); i++) {
                if (row.get(i) instanceof String value && result.columns().get(i).type() == SqlQueryResult.Type.NUMERIC) {
                    canonical.set(i, new BigDecimal(value).stripTrailingZeros());
                }
            }
            rows.add(canonical);
        }
        return rows;
    }

    private static HashMap<List<Object>, Integer> frequencies(List<List<Object>> rows) {
        var counts = new HashMap<List<Object>, Integer>();
        rows.forEach(row -> counts.merge(row, 1, Integer::sum));
        return counts;
    }
}
