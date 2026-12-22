package ru.analystgym.labs;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Оценивает ограниченный журнал доверенных HTTP-ответов и снимок состояния applications@1. */
@Component
class RestRules {
    private final ObjectReader responseJson;

    RestRules(ObjectMapper json) {
        this.responseJson = json.readerFor(JsonNode.class).with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    record Entry(String stepId, JsonNode request, JsonNode response) { }
    record Criterion(String criterionId, String state, String message) { }
    record Verdict(String kind, String outcome, List<Criterion> feedback) { }

    Verdict check(JsonNode configuration, JsonNode seed, JsonNode state, List<Entry> journal) {
        if (!seed.path("applications").isArray() || !state.path("applications").isArray()) return technical();
        var feedback = new ArrayList<Criterion>();
        for (var rule : configuration.path("rules")) {
            String type = rule.path("type").asText();
            boolean passed = switch (type) {
                case "response_status" -> status(rule, journal);
                case "response_header" -> header(rule, journal);
                case "response_json" -> jsonRule(rule, journal);
                case "response_field_equal" -> equalFields(rule, journal);
                case "intentional_calls" -> calls(rule, journal);
                case "same_idempotency_pair" -> idempotency(journal);
                case "created_resources" -> growth(seed, state) == rule.path("count").asInt();
                default -> false;
            };
            feedback.add(new Criterion("criterion-" + (feedback.size() + 1), passed ? "passed" : "failed",
                    rule.path("message").asText(message(type))));
        }
        return new Verdict("rest_check", !feedback.isEmpty() && feedback.stream().allMatch(c -> c.state().equals("passed"))
                ? "passed" : "incorrect", List.copyOf(feedback));
    }

    Verdict technical() {
        return new Verdict("rest_check", "technical_error", List.of(new Criterion("runtime", "technical_error",
                "Учебный рантайм не подтвердил состояние. Повторите после восстановления среды.")));
    }

    private static boolean status(JsonNode rule, List<Entry> journal) {
        return response(rule, journal).path("httpStatus").asInt() == rule.path("status").asInt();
    }

    private static JsonNode response(JsonNode selector, List<Entry> journal) {
        JsonNode found = MissingNode.getInstance();
        for (var entry : journal) {
            if (!entry.stepId().equals(text(selector, "stepId"))) continue;
            found = entry.response();
            if ("first".equals(text(selector, "occurrence"))) break;
        }
        return found;
    }

    private static boolean header(JsonNode rule, List<Entry> journal) {
        for (var item : response(rule, journal).path("headers")) {
            if (text(item, "name").equalsIgnoreCase(text(rule, "name"))
                    && ("exists".equals(text(rule, "operator")) || text(item, "value").equals(text(rule, "value")))) {
                return true;
            }
        }
        return false;
    }

    private boolean jsonRule(JsonNode rule, List<Entry> journal) {
        JsonNode value = field(rule, journal);
        return !value.isMissingNode() && ("exists".equals(text(rule, "operator")) || same(value, rule.get("value")));
    }

    private boolean equalFields(JsonNode rule, List<Entry> journal) {
        JsonNode left = field(rule.get("left"), journal);
        JsonNode right = field(rule.get("right"), journal);
        return !left.isMissingNode() && !right.isMissingNode() && same(left, right);
    }

    private JsonNode field(JsonNode selector, List<Entry> journal) {
        var body = response(selector, journal).path("body");
        String mediaType = text(body, "mediaType");
        if (!mediaType.equals("application/json") && !mediaType.endsWith("+json")) return MissingNode.getInstance();
        var parsed = parse(text(body, "text"));
        return parsed == null ? MissingNode.getInstance() : parsed.at(text(selector, "responsePointer"));
    }

    private static boolean same(JsonNode left, JsonNode right) {
        return left.equals((a, b) -> a.isNumber() && b.isNumber() ? a.decimalValue().compareTo(b.decimalValue())
                : (a.equals(b) ? 0 : 1), right);
    }

    private static boolean calls(JsonNode rule, List<Entry> journal) {
        return journal.stream()
                .filter(e -> text(e.request(), "method").equals(text(rule, "method")) && text(e.request(), "path").equals(text(rule, "path")))
                .filter(e -> !rule.has("stepId") || e.stepId().equals(text(rule, "stepId")))
                .filter(e -> !rule.has("expectedStatus") || e.response().path("httpStatus").asInt() == rule.get("expectedStatus").asInt())
                .count() >= rule.path("minimum").asInt();
    }

    private boolean idempotency(List<Entry> journal) {
        var seen = new java.util.HashSet<Creation>();
        for (var entry : journal) {
            if (!"POST".equals(text(entry.request(), "method")) || !"/applications".equals(text(entry.request(), "path"))
                    || entry.response().path("httpStatus").asInt() != 201) continue;
            String key = "";
            for (var item : entry.request().path("headers")) {
                if ("idempotency-key".equalsIgnoreCase(text(item, "name")) && item.path("enabled").asBoolean()) {
                    key = text(item, "value");
                    break;
                }
            }
            if (key.isBlank()) continue;
            var sent = parse(entry.request().at("/body/text").asText());
            var received = parse(entry.response().at("/body/text").asText());
            if (sent != null && sent.isObject() && received != null && received.path("id").isIntegralNumber()
                    && !seen.add(new Creation(key, sent, received.get("id")))) return true;
        }
        return false;
    }

    private static long growth(JsonNode seed, JsonNode state) {
        var prior = new java.util.HashSet<JsonNode>();
        for (var row : seed.path("applications")) prior.add(row.path("id"));
        long count = 0;
        for (var row : state.path("applications")) if (!prior.contains(row.path("id"))) count++;
        return count;
    }

    private JsonNode parse(String body) {
        try { return responseJson.readValue(body); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { return null; }
    }

    private static String text(JsonNode value, String field) { return value.path(field).asText(); }

    /** Подсказка для условия, к которому автор не написал свою фразу. */
    private static String message(String kind) {
        return switch (kind) {
            case "response_status" -> "Проверьте код ответа сервера";
            case "response_header" -> "Проверьте заголовки ответа сервера";
            case "response_json" -> "Проверьте данные в ответе сервера";
            case "response_field_equal" -> "Сравните данные в двух ответах: они должны совпадать";
            case "intentional_calls" -> "Выполните все запросы из условия задания";
            case "same_idempotency_pair" -> "Повторите запрос с тем же ключом и телом: сервер должен вернуть ту же заявку";
            case "created_resources" -> "Проверьте, сколько новых заявок создано";
            default -> "Критерий не поддерживается";
        };
    }

    private record Creation(String key, JsonNode submitted, JsonNode id) { }
}
