package ru.analystgym.labs.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Состояние заявок одной среды. Изменения и запись учебного ключа атомарны. */
final class ApplicationsState {
    static final Set<String> STATUSES = Set.of("NEW", "SUBMITTED", "APPROVED");
    private final TreeMap<Integer, Application> applications = new TreeMap<>();
    private final Map<String, Receipt> creationKeys = new HashMap<>();
    private final Map<Integer, Attachment> attachments = new TreeMap<>();
    private final int maxRows;
    private final int maxKeys;
    private long nextId = 1;
    private long nextAttachment = 1;
    private long attachmentBytes;

    record Application(int id, String client, String product, String status) { }
    record Page(List<Application> items, int page, int pageSize, int total) { }
    record AttachmentMeta(int id, int applicationId, String title, String mediaType, int sizeBytes, String checksum) { }
    record Attachment(AttachmentMeta meta, byte[] bytes) { }
    private record Body(String client, String product, String status) { }
    private record Receipt(Body body, Application result) { }

    ApplicationsState(int maxRows, int maxKeys, JsonNode seed) {
        this.maxRows = maxRows;
        this.maxKeys = maxKeys;
        if (seed == null) return;
        var rows = seed.path("applications");
        if (!seed.isObject() || seed.size() != 1 || !rows.isArray() || rows.size() > maxRows) {
            throw new IllegalArgumentException("Некорректная фикстура applications");
        }
        for (var row : rows) {
            var rawId = row.path("id");
            if (!row.isObject() || !rawId.isIntegralNumber() || !rawId.canConvertToInt() || rawId.intValue() <= 0) {
                throw new IllegalArgumentException("Некорректный ID фикстуры");
            }
            int id = rawId.intValue();
            var value = fields(((com.fasterxml.jackson.databind.node.ObjectNode) row).without("id"), null, "PUT");
            if (applications.putIfAbsent(id, row(id, value)) != null) {
                throw new IllegalArgumentException("Повторный ID фикстуры");
            }
            nextId = Math.max(nextId, (long) id + 1);
        }
    }

    synchronized Page list(TargetRequests.Query query) {
        long offset = (query.page() - 1L) * query.pageSize();
        var source = query.descending() ? applications.descendingMap() : applications;
        var items = new ArrayList<Application>();
        int total = 0;
        for (var row : source.values()) {
            if (query.status() != null && !query.status().equals(row.status())) continue;
            if (total >= offset && items.size() < query.pageSize()) items.add(row);
            total++;
        }
        return new Page(items, query.page(), query.pageSize(), total);
    }

    synchronized Application get(int id) {
        var result = applications.get(id);
        if (result == null) throw TargetProblem.missing();
        return result;
    }

    synchronized Application create(TargetAuth.Operation operation, String key, JsonNode body) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new TargetProblem(400, "invalid_idempotency_key", "Укажите корректный Idempotency-Key");
        }
        var value = fields(body, null, "POST");
        var receipt = creationKeys.get(key);
        if (receipt != null) {
            if (!receipt.body().equals(value)) throw new TargetProblem(409, "idempotency_conflict", "Ключ связан с другой заявкой");
            return receipt.result();
        }
        if (applications.size() >= maxRows || creationKeys.size() >= maxKeys || nextId > Integer.MAX_VALUE) {
            throw new TargetProblem(429, "state_limit", "Достигнут предел учебной среды");
        }
        operation.requireActive();
        var created = row((int) nextId++, value);
        applications.put(created.id(), created);
        creationKeys.put(key, new Receipt(value, created));
        return created;
    }

    synchronized Application update(TargetAuth.Operation operation, int id, JsonNode body, String method) {
        var previous = get(id);
        var value = fields(body, previous, method);
        operation.requireActive();
        var result = row(id, value);
        applications.put(id, result);
        return result;
    }

    synchronized Application submit(TargetAuth.Operation operation, int id) {
        var previous = get(id);
        if (!"NEW".equals(previous.status())) {
            throw new TargetProblem(409, "invalid_state", "Отправить можно только новую заявку");
        }
        operation.requireActive();
        var result = new Application(id, previous.client(), previous.product(), "SUBMITTED");
        applications.put(id, result);
        return result;
    }

    synchronized void delete(TargetAuth.Operation operation, int id) {
        get(id);
        operation.requireActive();
        applications.remove(id);
        var iterator = attachments.values().iterator();
        while (iterator.hasNext()) {
            var existing = iterator.next();
            if (existing.meta().applicationId() == id) {
                attachmentBytes -= existing.meta().sizeBytes();
                iterator.remove();
            }
        }
    }

    synchronized AttachmentMeta attach(TargetAuth.Operation operation, int id, TargetMultipart.Upload upload,
                                        long maxBytes, int maxCount) {
        get(id);
        if (upload.bytes().length + attachmentBytes > maxBytes || attachments.size() >= maxCount
                || nextAttachment > Integer.MAX_VALUE) {
            throw new TargetProblem(429, "attachment_limit", "Исчерпан объём вложений среды");
        }
        String checksum;
        try {
            checksum = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(upload.bytes()));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
        operation.requireActive();
        var meta = new AttachmentMeta((int) nextAttachment++, id, upload.title(), upload.media(), upload.bytes().length, checksum);
        attachments.put(meta.id(), new Attachment(meta, upload.bytes()));
        attachmentBytes += meta.sizeBytes();
        return meta;
    }

    synchronized Attachment attachment(int id) {
        var found = attachments.get(id);
        if (found == null) throw TargetProblem.missing();
        return found;
    }

    synchronized Map<String, Object> snapshot() {
        return Map.of("applications", List.copyOf(applications.values()),
                "attachments", attachments.values().stream().map(Attachment::meta).toList());
    }

    private static Body fields(JsonNode json, Application previous, String method) {
        if (!json.isObject()) throw TargetProblem.invalid("body", "Ожидается объект");
        boolean post = method.equals("POST");
        boolean patch = method.equals("PATCH");
        var fields = post ? Set.of("client", "product") : Set.of("client", "product", "status");
        var keys = json.fieldNames();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!fields.contains(key)) throw TargetProblem.invalid(key, "Поле недоступно для записи");
        }
        String client = field(json, "client", patch ? previous.client() : null);
        if (client.isBlank() || client.codePointCount(0, client.length()) > 120) {
            throw TargetProblem.invalid("client", "Имя клиента должно содержать от 1 до 120 символов");
        }
        String product = field(json, "product", patch ? previous.product() : null);
        if (!product.equals("GYM")) throw TargetProblem.invalid("product", "Доступен продукт GYM");
        String status = post ? "NEW" : field(json, "status", patch ? previous.status() : null);
        if (!STATUSES.contains(status)) throw TargetProblem.invalid("status", "Неизвестный статус");
        return new Body(client, product, status);
    }

    private static String field(JsonNode json, String key, String fallback) {
        var value = json.get(key);
        if (value == null && fallback != null) return fallback;
        if (value == null || !value.isTextual()) throw TargetProblem.invalid(key, "Ожидается текстовое значение");
        return key.equals("client") ? value.textValue().strip() : value.textValue();
    }

    private static Application row(int id, Body value) {
        return new Application(id, value.client(), value.product(), value.status());
    }
}
