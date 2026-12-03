package ru.analystgym.labs.runtime;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Ограниченное чтение и валидация HTTP-представлений шаблона. */
final class TargetRequests {
    static final String JSON = "application/json";
    static final String MERGE_PATCH = "application/merge-patch+json";
    static final ObjectMapper JSON_MAPPER = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(20).maxNumberLength(100).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    record Query(int page, int pageSize, boolean descending, String status) { }

    private TargetRequests() { }

    static void requireHeaders(HttpExchange exchange, int maxHeaders, int maxHeaderChars) {
        int count = 0;
        long chars = 0;
        for (var header : exchange.getRequestHeaders().entrySet()) {
            count += header.getValue().size();
            for (String value : header.getValue()) {
                chars += header.getKey().length() + value.length();
            }
        }
        if (count > maxHeaders || chars > maxHeaderChars || exchange.getRequestURI().toASCIIString().length() > maxHeaderChars) {
            throw new TargetProblem(431, "headers_too_large", "Слишком большие заголовки или адрес");
        }
    }

    static byte[] body(HttpExchange exchange, int limit, TargetAuth.Operation operation) throws IOException {
        String length = TargetAuth.single(exchange.getRequestHeaders(), "Content-Length");
        if (length != null) {
            try {
                if (Long.parseLong(length) > limit) {
                    throw new TargetProblem(413, "payload_too_large", "Размер запроса превышен");
                }
            } catch (NumberFormatException ex) {
                throw new TargetProblem(400, "invalid_body", "Некорректная длина тела");
            }
        }
        var bytes = new ByteArrayOutputStream(Math.min(limit, 8192));
        var input = exchange.getRequestBody();
        byte[] buffer = new byte[8192];
        int remaining = limit;
        while (true) {
            operation.requireActive();
            int count = input.read(buffer, 0, Math.min(buffer.length, remaining + 1));
            operation.requireActive();
            if (count < 0) {
                return bytes.toByteArray();
            }
            if (count > remaining) {
                throw new TargetProblem(413, "payload_too_large", "Размер запроса превышен");
            }
            bytes.write(buffer, 0, count);
            remaining -= count;
        }
    }

    static JsonNode json(byte[] body) {
        try {
            var parsed = JSON_MAPPER.readTree(utf8(body));
            if (parsed == null || parsed.isMissingNode()) {
                throw new TargetProblem(400, "invalid_json", "Передайте корректный JSON");
            }
            return parsed;
        } catch (JsonProcessingException | CharacterCodingException ex) {
            throw new TargetProblem(400, "invalid_json", "Передайте корректный JSON в UTF-8");
        }
    }

    static String utf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    /** Читает реквизиты учебного клиента из JSON, сохраняя строковые значения без преобразования. */
    static Map<String, String> tokenJson(byte[] bytes) {
        var value = json(bytes);
        if (!value.isObject() || value.size() > 4) {
            throw new TargetProblem(400, "invalid_request", "Передайте JSON-объект с реквизитами клиента");
        }
        var result = new HashMap<String, String>();
        var fields = value.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            if (!field.getValue().isTextual()) {
                throw new TargetProblem(400, "invalid_request", "Значения реквизитов клиента должны быть строками");
            }
            result.put(field.getKey(), field.getValue().textValue());
        }
        return result;
    }

    /** Строго читает небольшую OAuth-форму: повторные поля и битое кодирование недопустимы. */
    static Map<String, String> tokenForm(byte[] bytes) {
        var result = new HashMap<String, String>();
        try {
            String[] pairs = utf8(bytes).split("&", -1);
            if (pairs.length > 4) throw new IllegalArgumentException();
            for (String pair : pairs) {
                int separator = pair.indexOf('=');
                if (separator < 1) throw new IllegalArgumentException();
                String name = URLDecoder.decode(pair.substring(0, separator), StandardCharsets.UTF_8);
                String value = URLDecoder.decode(pair.substring(separator + 1), StandardCharsets.UTF_8);
                if (result.putIfAbsent(name, value) != null) throw new IllegalArgumentException();
            }
            return result;
        } catch (IllegalArgumentException | CharacterCodingException error) {
            throw new TargetProblem(400, "invalid_request", "Передайте корректную форму без повторных полей");
        }
    }

    static String mediaType(String value) {
        if (value == null) {
            return "";
        }
        int end = value.indexOf(';');
        return (end < 0 ? value : value.substring(0, end)).strip().toLowerCase(Locale.ROOT);
    }

    static void requireMediaType(HttpExchange exchange, String expected) {
        String raw = TargetAuth.single(exchange.getRequestHeaders(), "Content-Type");
        if (!expected.equals(mediaType(raw)) || !utf8MediaParameters(raw)) {
            throw new TargetProblem(415, "unsupported_media_type", "Ожидается " + expected);
        }
    }

    private static boolean utf8MediaParameters(String value) {
        int delimiter = value.indexOf(';');
        if (delimiter < 0) {
            return true;
        }
        String parameter = value.substring(delimiter + 1).strip().toLowerCase(Locale.ROOT);
        return parameter.equals("charset=utf-8") || parameter.equals("charset=\"utf-8\"");
    }

    static void accept(HttpExchange exchange, String offered) {
        var accept = exchange.getRequestHeaders().get("Accept");
        if (accept == null) {
            return;
        }
        String media = mediaType(offered);
        String wildcard = media.substring(0, media.indexOf('/')) + "/*";
        int specificity = -1;
        double quality = 0;
        for (String header : accept) {
            for (String part : header.split(",")) {
                String item = mediaType(part);
                int rank = item.equals(media) ? 2 : item.equals(wildcard) ? 1 : item.equals("*/*") ? 0 : -1;
                if (rank > -1 && rank >= specificity) {
                    double candidate = acceptedQuality(part);
                    quality = rank > specificity ? candidate : Math.max(quality, candidate);
                    specificity = rank;
                }
            }
        }
        if (quality <= 0) {
            throw new TargetProblem(406, "not_acceptable", "Учебный API не выдаёт этот формат ответа");
        }
    }

    private static double acceptedQuality(String token) {
        for (String parameter : token.split(";")) {
            if (parameter.strip().toLowerCase(Locale.ROOT).startsWith("q=")) {
                try {
                    double value = Double.parseDouble(parameter.strip().substring(2));
                    return value >= 0 && value <= 1 ? value : 0;
                } catch (NumberFormatException ex) {
                    return 0;
                }
            }
        }
        return 1;
    }

    static Query collectionQuery(String raw, int maxParams) {
        Map<String, String> fields = new HashMap<>();
        if (raw != null && !raw.isEmpty()) {
            String[] pairs = raw.split("&", -1);
            if (pairs.length > maxParams) {
                throw queryProblem();
            }
            for (String pair : pairs) {
                int i = pair.indexOf('=');
                if (i < 1) {
                    throw queryProblem();
                }
                try {
                    String name = URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8);
                    String value = URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8);
                    if (fields.putIfAbsent(name, value) != null) {
                        throw queryProblem();
                    }
                } catch (IllegalArgumentException ex) {
                    throw queryProblem();
                }
            }
        }
        int page = positive(fields.getOrDefault("page", "1"), Integer.MAX_VALUE, false);
        int size = positive(fields.getOrDefault("pageSize", "20"), 100, false);
        String sort = fields.getOrDefault("sort", "id");
        String status = fields.get("status");
        if ((!sort.equals("id") && !sort.equals("-id")) || (status != null && !ApplicationsState.STATUSES.contains(status))
                || fields.keySet().stream().anyMatch(key -> !key.equals("page") && !key.equals("pageSize")
                && !key.equals("sort") && !key.equals("status"))) {
            throw queryProblem();
        }
        return new Query(page, size, sort.equals("-id"), status);
    }

    static int pathId(String value) {
        return positive(value, Integer.MAX_VALUE, true);
    }

    private static int positive(String value, int max, boolean path) {
        if (value.length() <= 10 && value.matches("[1-9][0-9]*")) {
            long parsed = Long.parseLong(value);
            if (parsed <= max) {
                return (int) parsed;
            }
        }
        throw path ? new TargetProblem(400, "invalid_id", "Ожидается положительный ID в пути") : queryProblem();
    }

    private static TargetProblem queryProblem() {
        return new TargetProblem(400, "invalid_query", "Проверьте параметры запроса");
    }
}
