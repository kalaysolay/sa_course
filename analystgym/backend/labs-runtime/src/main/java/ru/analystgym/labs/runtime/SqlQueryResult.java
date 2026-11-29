package ru.analystgym.labs.runtime;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Типизированный снимок результата SELECT. Десятичное значение и bigint хранятся строками. */
public record SqlQueryResult(List<Column> columns, List<List<Object>> rows, boolean truncated) {
    /** Сохраняет null в таблице и защищает результат от повторного редактирования. */
    public SqlQueryResult {
        columns = List.copyOf(columns);
        int width = columns.size();
        if (rows.stream().anyMatch(row -> row.size() != width)) {
            throw new IllegalArgumentException("Размер строки отличается от числа колонок");
        }
        rows = rows.stream().map(row -> Collections.unmodifiableList(new ArrayList<>(row))).toList();
    }

    /** Имя и тип в порядке выдачи PostgreSQL. */
    public record Column(String name, Type type) {
        /** У метаданных должно быть определено имя и поддерживаемый тип. */
        public Column {
            Objects.requireNonNull(name);
            Objects.requireNonNull(type);
        }
    }

    /** Поддерживаемые скалярные типы PostgreSQL. */
    public enum Type {
        INTEGER("integer"), BIGINT("bigint"), NUMERIC("numeric"), TEXT("text"), VARCHAR("varchar"),
        BOOLEAN("boolean"), DATE("date"), TIMESTAMP("timestamp");

        private final String name;

        Type(String name) { this.name = name; }

        /** Стабильное имя в JSON результата. */
        @JsonValue
        public String sqlName() { return name; }

        static Type postgres(String value) {
            return switch (value) {
                case "int4" -> INTEGER;
                case "int8" -> BIGINT;
                case "numeric" -> NUMERIC;
                case "text" -> TEXT;
                case "varchar" -> VARCHAR;
                case "bool" -> BOOLEAN;
                case "date" -> DATE;
                case "timestamp" -> TIMESTAMP;
                default -> null;
            };
        }
    }
}
