package ru.analystgym.labs.runtime;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Закреплённая фикстура. Имена и значения отделены от команд PostgreSQL. */
public record SqlFixture(UUID revisionId, List<Table> tables) {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]{0,62}");

    /** Копирует верхний список, чтобы сохранённую редакцию нельзя было изменить через исходный объект. */
    public SqlFixture {
        Objects.requireNonNull(revisionId);
        tables = List.copyOf(tables);
    }

    /** Источник колонок, ключа и строк таблицы. Значения идут в порядке колонок. */
    public record Table(String name, List<Column> columns, List<String> primaryKey, List<List<Object>> rows) {
        /** Копирует строки с сохранением допустимых null. */
        public Table {
            columns = List.copyOf(columns);
            primaryKey = List.copyOf(primaryKey);
            rows = rows.stream().map(row -> Collections.unmodifiableList(new ArrayList<>(row))).toList();
        }
    }

    /** Колонка без авторских выражений, функций и значений по умолчанию. */
    public record Column(String name, Type type, boolean nullable) {
        /** Каждая колонка должна явно указывать поддерживаемый тип. */
        public Column {
            Objects.requireNonNull(type);
        }
    }

    /** Типы фиксированного подмножества PostgreSQL и соответствующие представления JDBC. */
    public enum Type {
        INTEGER(Types.INTEGER, Integer.class), BIGINT(Types.BIGINT, Long.class), NUMERIC(Types.NUMERIC, BigDecimal.class),
        TEXT(Types.VARCHAR, String.class), BOOLEAN(Types.BOOLEAN, Boolean.class), DATE(Types.DATE, LocalDate.class);

        final int jdbcType;
        final Class<?> valueType;

        Type(int jdbcType, Class<?> valueType) {
            this.jdbcType = jdbcType;
            this.valueType = valueType;
        }
    }

    void validate(SqlWorkspaces.Limits limits, Set<String> reserved) {
        if (tables.size() > limits.maxTables()) throw invalid("Слишком много таблиц");
        long bytes = 0;
        long rows = 0;
        var tableNames = new HashSet<String>();
        for (var table : tables) {
            bytes += identifier(table.name(), reserved, tableNames);
            if (table.columns().isEmpty() || table.columns().size() > limits.maxColumnsPerTable()) {
                throw invalid("Неверное число колонок");
            }
            var columns = new HashSet<String>();
            for (var column : table.columns()) {
                bytes += identifier(column.name(), reserved, columns) + column.type().name().length() + 1;
            }
            if (!columns.containsAll(table.primaryKey()) || Set.copyOf(table.primaryKey()).size() != table.primaryKey().size()) {
                throw invalid("Первичный ключ ссылается на отсутствующие или повторяющиеся колонки");
            }
            for (var keyColumn : table.primaryKey()) bytes += keyColumn.length();
            rows += table.rows().size();
            if (rows > limits.maxSeedRows()) throw invalid("Слишком много строк фикстуры");
            for (var row : table.rows()) {
                if (row.size() != table.columns().size()) throw invalid("Число значений отличается от числа колонок");
                for (int i = 0; i < row.size(); i++) {
                    var column = table.columns().get(i);
                    bytes += valueBytes(column, table.primaryKey().contains(column.name()), row.get(i), limits.maxFixtureBytes());
                    if (bytes > limits.maxFixtureBytes()) throw invalid("Превышен размер фикстуры");
                }
            }
        }
        if (bytes > limits.maxFixtureBytes()) throw invalid("Превышен размер фикстуры");
    }

    private static int identifier(String name, Set<String> reserved, Set<String> names) {
        if (name == null || !IDENTIFIER.matcher(name).matches() || reserved.contains(name) || !names.add(name)) {
            throw invalid("Имена таблиц и колонок должны быть уникальными допустимыми идентификаторами");
        }
        return name.length();
    }

    private static long valueBytes(Column column, boolean key, Object value, int budget) {
        if (value == null) {
            if (key || !column.nullable()) throw invalid("Пустое значение недопустимо для колонки");
            return 1;
        }
        if (!column.type().valueType.isInstance(value)) throw invalid("Тип значения не соответствует колонке");
        if (value instanceof String text) {
            if (text.length() > budget || text.indexOf('\0') >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
                throw invalid("Недопустимый текст фикстуры");
            }
            return text.getBytes(StandardCharsets.UTF_8).length + 1L;
        }
        if (value instanceof BigDecimal decimal) {
            // Оцениваем развёрнутую величину без построения строки с произвольным показателем степени.
            long scale = decimal.scale();
            return Math.max((long) decimal.precision() - Math.min(scale, 0), scale) + 3;
        }
        return value.toString().length() + 1L;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
