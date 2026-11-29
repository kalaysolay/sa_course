package ru.analystgym.content;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.string;
import static ru.analystgym.content.LessonDocuments.uuid;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Проверяет структурированные данные фикстуры и собирает точные ссылки на вложения. */
@Component
public class FixtureSchema {
    private static final Set<String> STATUSES = Set.of("NEW", "SUBMITTED", "APPROVED");
    private static final Set<String> SQL_TYPES = Set.of("integer", "bigint", "numeric", "text", "boolean", "date");
    private final int maxRows;
    private final int maxTables;
    private final int maxColumns;
    private final int maxAttachments;

    public FixtureSchema(@Value("${content.fixtures.max-rows:1000}") int maxRows,
                         @Value("${content.fixtures.max-tables:4}") int maxTables,
                         @Value("${content.fixtures.max-columns:32}") int maxColumns,
                         @Value("${content.fixtures.max-attachments:64}") int maxAttachments) {
        if (maxRows < 1 || maxTables < 1 || maxColumns < 1 || maxAttachments < 1) {
            throw new IllegalArgumentException("Пределы фикстур должны быть положительными");
        }
        this.maxRows = maxRows;
        this.maxTables = maxTables;
        this.maxColumns = maxColumns;
        this.maxAttachments = maxAttachments;
    }

    /** Возвращает ID готовых файлов, необходимых для фиксации снимка. */
    public List<UUID> validate(String kind, JsonNode data) {
        return switch (kind) {
            case "rest" -> rest(data);
            case "sql" -> {
                sql(data);
                yield List.of();
            }
            default -> throw LessonProblem.invalid("kind", "Укажите rest или sql");
        };
    }

    private List<UUID> rest(JsonNode data) {
        keys(data, "data", "applications", "attachments");
        var rows = array(data.get("applications"), "data.applications", maxRows);
        var ids = new HashSet<Integer>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            String path = "data.applications[" + i + "]";
            keys(row, path, "id", "client", "product", "status");
            if (!ids.add(positive(row.get("id"), path + ".id"))) {
                throw LessonProblem.invalid(path + ".id", "ID заявки повторяется");
            }
            var client = string(row.get("client"), path + ".client", 240);
            if (client.codePointCount(0, client.length()) > 120 || !client.equals(client.strip())) {
                throw LessonProblem.invalid(path + ".client", "Используйте до 120 символов без пробелов по краям");
            }
            if (!"GYM".equals(row.path("product").textValue())) {
                throw LessonProblem.invalid(path + ".product", "Шаблон использует продукт GYM");
            }
            if (!row.path("status").isTextual() || !STATUSES.contains(row.get("status").textValue())) {
                throw LessonProblem.invalid(path + ".status", "Укажите NEW, SUBMITTED или APPROVED");
            }
        }
        if (!data.has("attachments")) return List.of();
        var items = array(data.get("attachments"), "data.attachments", maxAttachments);
        var files = new ArrayList<UUID>();
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            String path = "data.attachments[" + i + "]";
            keys(item, path, "applicationId", "title", "assetId");
            if (!ids.contains(positive(item.get("applicationId"), path + ".applicationId"))) {
                throw LessonProblem.invalid(path + ".applicationId", "Заявка отсутствует в фикстуре");
            }
            string(item.get("title"), path + ".title", 120);
            files.add(uuid(item.get("assetId"), path + ".assetId"));
        }
        return files.stream().distinct().sorted().toList();
    }

    private void sql(JsonNode data) {
        keys(data, "data", "tables");
        var tables = array(data.get("tables"), "data.tables", maxTables);
        var names = new HashSet<String>();
        int remainingRows = maxRows;
        for (int i = 0; i < tables.size(); i++) {
            var table = tables.get(i);
            var path = "data.tables[" + i + "]";
            keys(table, path, "name", "columns", "primaryKey", "rows");
            if (!names.add(identifier(table.get("name"), path + ".name"))) {
                throw LessonProblem.invalid(path + ".name", "Таблица указана дважды");
            }
            var columns = columns(table.get("columns"), path);
            var primaryKey = primaryKey(table.get("primaryKey"), columns, path);
            var rows = array(table.get("rows"), path + ".rows", remainingRows);
            remainingRows -= rows.size();
            var seen = new HashSet<List<JsonNode>>();
            for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
                var row = rows.get(rowIndex);
                var rowPath = path + ".rows[" + rowIndex + "]";
                if (!row.isArray() || row.size() != columns.size()) {
                    throw LessonProblem.invalid(rowPath, "Число значений должно совпадать с числом колонок");
                }
                for (int n = 0; n < columns.size(); n++) {
                    cell(row.get(n), columns.get(n), rowPath + "[" + n + "]");
                }
                if (!primaryKey.isEmpty()) {
                    var key = primaryKey.stream().map(index -> canonical(row.get(index), columns.get(index))).toList();
                    if (!seen.add(key)) throw LessonProblem.invalid(rowPath, "Первичный ключ уже используется");
                }
            }
        }
    }

    private List<Column> columns(JsonNode value, String path) {
        var entries = array(value, path + ".columns", maxColumns);
        if (entries.isEmpty()) throw LessonProblem.invalid(path + ".columns", "Добавьте колонки");
        var columns = new ArrayList<Column>();
        var names = new HashSet<String>();
        for (int i = 0; i < entries.size(); i++) {
            var item = entries.get(i);
            var field = path + ".columns[" + i + "]";
            keys(item, field, "name", "type", "nullable");
            var name = identifier(item.get("name"), field + ".name");
            var type = string(item.get("type"), field + ".type", 30);
            if (!names.add(name)) throw LessonProblem.invalid(field + ".name", "Колонка указана дважды");
            if (!SQL_TYPES.contains(type)) throw LessonProblem.invalid(field + ".type", "Тип колонки не поддерживается");
            if (!item.path("nullable").isBoolean()) throw LessonProblem.invalid(field + ".nullable", "Ожидается boolean");
            columns.add(new Column(name, type, item.get("nullable").booleanValue()));
        }
        return columns;
    }

    private List<Integer> primaryKey(JsonNode value, List<Column> columns, String path) {
        var keys = array(value, path + ".primaryKey", maxColumns);
        var byName = new HashMap<String, Integer>();
        for (int i = 0; i < columns.size(); i++) byName.put(columns.get(i).name(), i);
        var result = new ArrayList<Integer>();
        for (var field : keys) {
            Integer index = byName.get(identifier(field, path + ".primaryKey"));
            if (index == null || columns.get(index).nullable() || result.contains(index)) {
                throw LessonProblem.invalid(path + ".primaryKey", "Назовите уникальные колонки без NULL");
            }
            result.add(index);
        }
        return result;
    }

    private static JsonNode canonical(JsonNode value, Column column) {
        if (!"numeric".equals(column.type())) return value;
        return com.fasterxml.jackson.databind.node.TextNode.valueOf(new BigDecimal(value.textValue()).stripTrailingZeros().toPlainString());
    }

    private static void cell(JsonNode value, Column column, String path) {
        boolean valid = value.isNull() ? column.nullable() : switch (column.type()) {
            case "integer" -> value.isIntegralNumber() && value.canConvertToInt();
            case "bigint" -> value.isIntegralNumber() && value.canConvertToLong();
            case "numeric" -> value.isTextual() && value.textValue().length() <= 128 && value.textValue().matches("-?\\d+(\\.\\d+)?");
            case "boolean" -> value.isBoolean();
            case "text" -> value.isTextual() && value.textValue().length() <= 8000 && value.textValue().indexOf(0) < 0;
            case "date" -> validDate(value);
            default -> false;
        };
        if (!valid) throw LessonProblem.invalid(path, "Значение не совпадает с типом " + column.type());
    }

    private static boolean validDate(JsonNode value) {
        if (!value.isTextual() || !value.textValue().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return false;
        try {
            return LocalDate.parse(value.textValue()).getYear() > 0;
        } catch (java.time.format.DateTimeParseException invalid) {
            return false;
        }
    }

    private static String identifier(JsonNode value, String path) {
        String name = string(value, path, 48);
        if (!name.matches("[a-z][a-z0-9_]*") || name.startsWith("pg_")) {
            throw LessonProblem.invalid(path, "Используйте обычное имя таблицы или колонки");
        }
        return name;
    }

    private static int positive(JsonNode value, String path) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() <= 0) {
            throw LessonProblem.invalid(path, "Требуется положительный ID");
        }
        return value.intValue();
    }

    private static JsonNode array(JsonNode value, String path, int limit) {
        if (value == null || !value.isArray() || value.size() > limit) {
            throw LessonProblem.invalid(path, "Ожидается массив до " + limit + " элементов");
        }
        return value;
    }

    private record Column(String name, String type, boolean nullable) { }
}
