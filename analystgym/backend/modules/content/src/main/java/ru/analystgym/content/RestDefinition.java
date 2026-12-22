package ru.analystgym.content;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.string;
import static ru.analystgym.content.LessonDocuments.uuid;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Ограниченный авторский контракт applications@1. Политика сети задаётся рантаймом. */
@Component
public class RestDefinition {
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> AUTH = Set.of("none", "bearer", "basic", "api_key");
    private static final Set<String> SOURCES = Set.of("none", "session.read", "session.write");
    private static final Set<String> EDITABLE = Set.of("method", "path", "pathParameters", "query", "headers", "auth", "body");
    private static final Set<String> ROW_SECTIONS = Set.of("query", "headers");
    private static final List<String> BODY_MODES = List.of("none", "raw", "binary", "multipart");
    private static final Set<String> HEADERS =Set.of("accept", "idempotency-key", "x-correlation-id", "x-trace-id");
    private static final Set<String> MEDIA = Set.of("application/json", "application/merge-patch+json",
            "text/plain", "application/xml", "application/octet-stream", "application/x-www-form-urlencoded");
    private final int maxBody;

    public RestDefinition(@Value("${labs.rest.max-request-bytes:131072}") int maxBody) {
        if (maxBody < 1) throw new IllegalArgumentException("HTTP-предел запроса должен быть положительным");
        this.maxBody = maxBody;
    }

    /** Поля ученика. Здесь отсутствуют эталон, фикстура и правила оценки. */
    public record PublicRest(String title, String instructions, String trainingAuth, JsonNode starter,
                             JsonNode editable, JsonNode fixedRows, JsonNode bodyModes, JsonNode steps,
                             JsonNode hints) { }

    /** Ссылка на файл в starter или закрытом эталоне. */
    public record FileUse(UUID assetId, String mode, String path) { }

    /** Проверяет авторский снимок и возвращает его явно выбранную фикстуру. */
    public UUID validate(JsonNode value) {
        keys(value, "authorConfig", "kind", "title", "instructions", "template", "fixtureRevisionId",
                "trainingAuth", "starter", "editable", "fixedRows", "bodyModes", "steps", "hints", "referenceActions", "checks");
        if (!"rest".equals(value.path("kind").asText())) throw LessonProblem.invalid("authorConfig.kind", "Ожидается rest");
        string(value.get("title"), "authorConfig.title", 240);
        string(value.get("instructions"), "authorConfig.instructions", 16000);
        var template = value.get("template");
        keys(template, "authorConfig.template", "id", "version");
        if (!"applications".equals(template.path("id").asText()) || !template.path("version").isIntegralNumber()
                || !template.path("version").canConvertToInt() || template.get("version").intValue() != 1) {
            throw LessonProblem.invalid("authorConfig.template", "Доступен applications@1");
        }
        choice(value.get("trainingAuth"), "authorConfig.trainingAuth", AUTH);
        var fixture = uuid(value.get("fixtureRevisionId"), "authorConfig.fixtureRevisionId");
        starter(value.get("starter"), "authorConfig.starter");
        var editable = new HashSet<String>();
        for (var entry : array(value.get("editable"), "authorConfig.editable", EDITABLE.size())) {
            if (!editable.add(choice(entry, "authorConfig.editable", EDITABLE))) throw LessonProblem.invalid("editable", "Поле повторяется");
        }
        fixedRows(value, "authorConfig.fixedRows");
        bodyModes(value, "authorConfig.bodyModes");
        var steps = new HashSet<String>();
        for (var step : array(value.get("steps"), "authorConfig.steps", 20)) {
            keys(step, "steps", "id", "instruction", "title", "starter", "editable", "fixedRows", "bodyModes", "authorization");
            fixedRows(step, "steps.fixedRows");
            bodyModes(step, "steps.bodyModes");
            var id = token(step.get("id"), "steps.id");
            if (!steps.add(id)) throw LessonProblem.invalid("steps.id", "Шаг повторяется");
            string(step.get("instruction"), "steps.instruction", 4000);
            if (step.has("title")) string(step.get("title"), "steps.title", 240);
            if (step.has("starter")) starter(step.get("starter"), "steps.starter");
            // Иначе форма откроется с форматом, который сервер не примет.
            var prepared = (step.has("starter") ? step : value).path("starter").path("body").path("mode");
            if (!allowsBodyMode(step.has("bodyModes") ? step : value, prepared)) {
                throw LessonProblem.invalid("steps.bodyModes", "Формат тела подготовленного запроса должен быть среди доступных ученику");
            }
            if (step.has("authorization")) choice(step.get("authorization"), "steps.authorization", Set.of("none", "read", "write"));
            if (step.has("editable")) {
                var fields = new HashSet<String>();
                for (var field : array(step.get("editable"), "steps.editable", EDITABLE.size())) {
                    if (!fields.add(choice(field, "steps.editable", EDITABLE))) throw LessonProblem.invalid("steps.editable", "Поле повторяется");
                }
            }
        }
        if (steps.isEmpty()) throw LessonProblem.invalid("authorConfig.steps", "Добавьте хотя бы один шаг");
        for (var hint : array(value.get("hints"), "authorConfig.hints", 10)) string(hint, "hints", 4000);
        var actions = array(value.get("referenceActions"), "authorConfig.referenceActions", 10);
        if (actions.isEmpty()) throw LessonProblem.invalid("referenceActions", "Добавьте эталонный запрос");
        for (var action : actions) {
            keys(action, "referenceActions", "stepId", "authSource", "requestSource", "request");
            step(action.get("stepId"), steps);
            choice(action.get("authSource"), "referenceActions.authSource", SOURCES);
            if (action.has("request")) {
                if (action.has("requestSource")) throw LessonProblem.invalid("referenceActions", "Укажите один источник запроса");
                starter(action.get("request"), "referenceActions.request");
            } else if (!"starter".equals(action.path("requestSource").asText())) {
                throw LessonProblem.invalid("referenceActions.requestSource", "Укажите starter или явный запрос");
            }
        }
        rules(value.get("checks"), steps);
        return fixture;
    }

    /** Формирует безопасное представление изучаемого действия. */
    public PublicRest publicView(JsonNode config) {
        var modes = JsonNodeFactory.instance.arrayNode();
        BODY_MODES.forEach(modes::add);
        return new PublicRest(config.path("title").asText(), config.path("instructions").asText(),
                config.path("trainingAuth").asText(), config.get("starter"), config.get("editable"),
                config.path("fixedRows").isArray() ? config.get("fixedRows") : JsonNodeFactory.instance.arrayNode(),
                config.path("bodyModes").isArray() ? config.get("bodyModes") : modes, config.get("steps"), config.get("hints"));
    }

    /** Собирает только ссылки, хранящиеся в определении, без байтов и учётных данных. */
    public List<FileUse> fileUses(JsonNode config) {
        var files = new ArrayList<FileUse>();
        fileUse(config.path("starter").path("body"), "authorConfig.starter.body").ifPresent(files::add);
        for (int index = 0; index < config.path("steps").size(); index++) {
            fileUse(config.path("steps").get(index).path("starter").path("body"), "authorConfig.steps[" + index + "].starter.body")
                    .ifPresent(files::add);
        }
        var actions = config.path("referenceActions");
        for (int index = 0; index < actions.size(); index++) {
            fileUse(actions.get(index).path("request").path("body"), "authorConfig.referenceActions[" + index + "].request.body")
                    .ifPresent(files::add);
        }
        return List.copyOf(files);
    }

    /** Подготовленный запрос каждого блока — открытая авторская настройка, независимая от закрытого эталона. */
    public JsonNode forStep(JsonNode config, JsonNode stepId) {
        requireStep(stepId, config);
        var result = ((ObjectNode) config).deepCopy();
        for (var step : config.path("steps")) {
            if (!step.path("id").equals(stepId)) continue;
            if (step.has("starter")) result.set("starter", step.get("starter").deepCopy());
            if (step.has("editable")) result.set("editable", step.get("editable").deepCopy());
            if (step.has("fixedRows")) result.set("fixedRows", step.get("fixedRows").deepCopy());
            if (step.has("bodyModes")) result.set("bodyModes", step.get("bodyModes").deepCopy());
            if (step.has("authorization") && !"none".equals(step.path("authorization").asText())) {
                boolean auth = false;
                for (var field : result.path("editable")) if (field.asText().equals("auth")) auth = true;
                if (!auth) ((com.fasterxml.jackson.databind.node.ArrayNode) result.path("editable")).add("auth");
            }
            break;
        }
        return result;
    }

    /** Возвращает ссылку только у двух поддерживаемых файловых режимов. */
    public static Optional<FileUse> fileUse(JsonNode body, String path) {
        String mode = body.path("mode").asText();
        if (!mode.equals("binary") && !mode.equals("multipart")) return Optional.empty();
        return Optional.of(new FileUse(uuid(body.get("assetId"), path + ".assetId"), mode, path + ".assetId"));
    }

    /** Преобразует статически проверенный starter в плоскую команду шлюза. */
    public ObjectNode gatewayStarter(JsonNode source, String authSource) {
        var body = ((ObjectNode) source).deepCopy();
        body.remove(java.util.List.of("pathTemplate", "pathParameters"));
        body.put("path", expand(source, "pathTemplate")).put("authSource", authSource);
        return body;
    }

    /** Черновик допускает незавершённые поля: запрет исполнения не должен мешать автосохранению. */
    public void draftRequest(JsonNode source) {
        keys(source, "request", "kind", "method", "path", "query", "headers", "body");
        if (!"rest".equals(source.path("kind").asText())) throw LessonProblem.invalid("request.kind", "Ожидается rest");
        choice(source.get("method"), "request.method", METHODS);
        draftText(source.get("path"), "request.path", 200);
        for (String name : java.util.List.of("query", "headers")) {
            for (var pair : array(source.get(name), "request." + name, name.equals("headers") ? 16 : 32)) {
                keys(pair, "request." + name, "name", "value", "enabled");
                draftText(pair.get("name"), "request." + name + ".name", 80);
                draftText(pair.get("value"), "request." + name + ".value", 1000);
                if (!pair.path("enabled").isBoolean()) throw LessonProblem.invalid("request." + name, "Неверное состояние поля");
                if (name.equals("headers") && java.util.Set.of("authorization", "proxy-authorization", "cookie", "set-cookie", "x-api-key")
                        .contains(pair.path("name").asText().trim().toLowerCase(java.util.Locale.ROOT))) {
                    throw LessonProblem.invalid("request.headers", "Не сохраняйте данные авторизации в заголовках");
                }
            }
        }
        var value = source.path("body");
        var mode = choice(value.get("mode"), "request.body.mode", Set.of("none", "raw", "binary", "multipart"));
        switch (mode) {
            case "none" -> keys(value, "request.body", "mode");
            case "raw" -> {
                keys(value, "request.body", "mode", "mediaType", "text");
                draftText(value.get("mediaType"), "request.body.mediaType", 120);
                draftText(value.get("text"), "request.body.text", maxBody);
            }
            case "binary", "multipart" -> {
                keys(value, "request.body", mode.equals("binary") ? new String[]{"mode", "assetId"} : new String[]{"mode", "assetId", "title"});
                draftText(value.get("assetId"), "request.body.assetId", 36);
                if (mode.equals("multipart")) draftText(value.get("title"), "request.body.title", 480);
            }
            default -> throw new IllegalStateException("Неподдерживаемый режим HTTP");
        }
    }

    private static void draftText(JsonNode value, String path, int maxBytes) {
        if (value == null || !value.isTextual() || value.textValue().getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw LessonProblem.invalid(path, "Значение превышает допустимый размер или имеет неверный формат");
        }
    }

    /** Проверяет и нормализует назначение, поля редактирования и тип тела. */
    public ObjectNode learnerRequest(JsonNode source, JsonNode config, String authSource) {
        keys(source, "command", "kind", "method", "path", "query", "headers", "auth", "body");
        if (!"rest".equals(source.path("kind").asText())) throw LessonProblem.invalid("command.kind", "Ожидается rest");
        String method = choice(source.get("method"), "command.method", METHODS);
        String path = string(source.get("path"), "command.path", 200);
        route(path, "command.path");
        if ("/token".equals(path) && !"none".equals(authSource)) {
            throw LessonProblem.invalid("command.auth", "Учебный /token получает реквизиты клиента из формы; Bearer используется в запросе ресурса");
        }
        pairs(source.get("query"), "command.query", false);
        pairs(source.get("headers"), "command.headers", true);
        body(source.get("body"), "command.body", method, path);
        var base = gatewayStarter(config.get("starter"), "none");
        var editable = new HashSet<String>();
        config.path("editable").forEach(entry -> editable.add(entry.asText()));
        for (String name : Set.of("method", "path", "query", "headers", "body")) {
            boolean canEdit = editable.contains(name) || name.equals("path") && editable.contains("pathParameters")
                    && samePathShape(source.get("path").asText(), base.get("path").asText());
            if (!canEdit && !base.get(name).equals(source.get(name))) {
                throw LessonProblem.invalid("command." + name, "Поле закреплено условием упражнения");
            }
        }
        for (var section : config.path("fixedRows")) {
            String name = section.asText();
            if (!sameRows(source.get(name), base.get(name))) {
                throw LessonProblem.invalid("command." + name, "В этом упражнении можно менять только значения готовых строк");
            }
        }
        if (!allowsBodyMode(config, source.path("body").path("mode"))) {
            throw LessonProblem.invalid("command.body.mode", "Этот формат тела недоступен в упражнении");
        }
        if (!editable.contains("auth") && !"none".equals(authSource)) {
            throw LessonProblem.invalid("command.auth", "Авторизация закреплена условием упражнения");
        }
        var result = ((ObjectNode) source).deepCopy();
        result.remove(java.util.List.of("kind", "auth"));
        result.put("authSource", authSource);
        return result;
    }

    /** Необязательный список разделов, где ученик меняет значения, но не добавляет и не убирает строки. */
    private static void fixedRows(JsonNode owner, String path) {
        if (!owner.has("fixedRows")) return;
        var sections = new HashSet<String>();
        for (var entry : array(owner.get("fixedRows"), path, ROW_SECTIONS.size())) {
            if (!sections.add(choice(entry, path, ROW_SECTIONS))) throw LessonProblem.invalid(path, "Раздел повторяется");
        }
    }

    /** Необязательный непустой список форматов тела, из которых выбирает ученик. */
    private static void bodyModes(JsonNode owner, String path) {
        if (!owner.has("bodyModes")) return;
        var modes = new HashSet<String>();
        for (var entry : array(owner.get("bodyModes"), path, BODY_MODES.size())) {
            if (!modes.add(choice(entry, path, Set.copyOf(BODY_MODES)))) throw LessonProblem.invalid(path, "Формат повторяется");
        }
        if (modes.isEmpty()) throw LessonProblem.invalid(path, "Оставьте хотя бы один формат тела");
    }

    /** Без настройки доступны все форматы: ранее созданные задания работают как прежде. */
    private static boolean allowsBodyMode(JsonNode owner, JsonNode mode) {
        if (!owner.path("bodyModes").isArray()) return true;
        for (var entry : owner.get("bodyModes")) if (entry.equals(mode)) return true;
        return false;
    }

    /** Состав строк совпадает с подготовленным запросом: отличаться могут только значения. */
    private static boolean sameRows(JsonNode actual, JsonNode prepared) {
        if (actual.size() != prepared.size()) return false;
        for (int index = 0; index < actual.size(); index++) {
            if (!actual.get(index).path("name").equals(prepared.get(index).path("name"))
                    || !actual.get(index).path("enabled").equals(prepared.get(index).path("enabled"))) return false;
        }
        return true;
    }

    private void starter(JsonNode value, String field) {
        keys(value, field, "method", "pathTemplate", "pathParameters", "query", "headers", "body");
        String method = choice(value.get("method"), field + ".method", METHODS);
        pairs(value.get("pathParameters"), field + ".pathParameters", false);
        String path = expand(value, "pathTemplate");
        route(path, field + ".pathTemplate");
        pairs(value.get("query"), field + ".query", false);
        pairs(value.get("headers"), field + ".headers", true);
        body(value.get("body"), field + ".body", method, path);
    }

    private static String expand(JsonNode value, String field) {
        String path = string(value.get(field), field, 200);
        for (var pair : value.path("pathParameters")) {
            if (!pair.path("enabled").asBoolean()) continue;
            String marker = "{" + pair.path("name").asText() + "}";
            String replacement = pair.path("value").asText();
            if (!path.contains(marker) || !replacement.matches("[A-Za-z0-9_-]{1,32}")) {
                throw LessonProblem.invalid("pathParameters", "Неподдерживаемое значение параметра пути");
            }
            path = path.replace(marker, replacement);
        }
        return path;
    }

    private static void route(String path, String field) {
        try {
            var uri = URI.create(path);
            String decoded = uri.getPath();
            if (!path.startsWith("/") || path.startsWith("//") || uri.isAbsolute() || uri.getRawAuthority() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || decoded == null
                    || decoded.startsWith("//") || decoded.contains("\\") || decoded.contains("{") || decoded.contains("}")
                    || decoded.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.isWhitespace(c))
                    || java.util.Arrays.stream(decoded.split("/", -1)).anyMatch(part -> Set.of(".", "..", "_control").contains(part))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException error) {
            throw LessonProblem.invalid(field, "Укажите относительный путь учебного API без служебных сегментов. Query-параметры задаются отдельно");
        }
    }

    private static boolean samePathShape(String current, String starter) {
        return current.replaceFirst("^/([a-z]+)/[^/]+", "/$1/{id}")
                .equals(starter.replaceFirst("^/([a-z]+)/[^/]+", "/$1/{id}"));
    }

    private static void pairs(JsonNode value, String path, boolean header) {
        for (var pair : array(value, path, header ? 16 : 32)) {
            keys(pair, path, "name", "value", "enabled");
            String name = string(pair.get("name"), path + ".name", 80);
            var data = pair.path("value");
            if (!data.isTextual() || data.textValue().length() > 1000 || !pair.path("enabled").isBoolean()
                    || name.codePoints().anyMatch(Character::isISOControl)
                    || data.textValue().codePoints().anyMatch(Character::isISOControl)
                    || header && !HEADERS.contains(name.toLowerCase(java.util.Locale.ROOT))) {
                throw LessonProblem.invalid(path, "Имя, значение или состояние поля вне учебного профиля");
            }
        }
    }

    private void body(JsonNode value, String field, String method, String route) {
        String mode = choice(value == null ? null : value.get("mode"), field + ".mode", Set.of("none", "raw", "binary", "multipart"));
        switch (mode) {
            case "none" -> keys(value, field, "mode");
            case "raw" -> {
                keys(value, field, "mode", "mediaType", "text");
                choice(value.get("mediaType"), field + ".mediaType", MEDIA);
                var text = value.path("text");
                if (!text.isTextual() || text.textValue().getBytes(StandardCharsets.UTF_8).length > maxBody) {
                    throw LessonProblem.invalid(field + ".text", "Тело запроса превышает лимит или имеет неверный формат");
                }
            }
            case "binary" -> {
                keys(value, field, "mode", "assetId");
                if (!"POST".equals(method) || !"/echo".equals(route)) {
                    throw LessonProblem.invalid(field + ".mode", "Бинарный файл доступен в POST /echo");
                }
                uuid(value.get("assetId"), field + ".assetId");
            }
            case "multipart" -> {
                keys(value, field, "mode", "assetId", "title");
                if (!"POST".equals(method) || !route.matches("/applications/[A-Za-z0-9_-]{1,32}/attachments")) {
                    throw LessonProblem.invalid(field + ".mode", "Файл доступен в POST вложений заявки");
                }
                String title = string(value.get("title"), field + ".title", 480);
                if (title.codePointCount(0, title.length()) > 120 || title.codePoints().anyMatch(Character::isISOControl)) {
                    throw LessonProblem.invalid(field + ".title", "Укажите до 120 символов без управляющих знаков");
                }
                uuid(value.get("assetId"), field + ".assetId");
            }
            default -> throw new IllegalStateException("Неподдерживаемый режим HTTP");
        }
    }

    private static void rules(JsonNode checks, Set<String> steps) {
        keys(checks, "checks", "kind", "rules");
        if (!"rest_state".equals(checks.path("kind").asText())) throw LessonProblem.invalid("checks.kind", "Ожидается rest_state");
        var rules = array(checks.get("rules"), "checks.rules", 20);
        if (rules.isEmpty()) throw LessonProblem.invalid("checks.rules", "Добавьте критерий проверки");
        for (var entry : rules) {
            JsonNode rule = entry;
            // Фраза для ученика одинаково устроена у всех видов условий, остальные поля проверяет свой вид.
            if (entry.has("message")) {
                string(entry.get("message"), "checks.rules.message", 300);
                rule = ((ObjectNode) entry).deepCopy().without("message");
            }
            switch (rule.path("type").asText()) {
                case "response_status" -> {
                    keys(rule, "checks.rules", "type", "stepId", "status", "occurrence");
                    selector(rule, steps);
                    number(rule.get("status"), "checks.rules.status", 100, 599);
                }
                case "response_header" -> {
                    keys(rule, "checks.rules", "type", "stepId", "occurrence", "name", "operator", "value");
                    selector(rule, steps);
                    String header = string(rule.get("name"), "checks.rules.name", 80);
                    if (!header.matches("[A-Za-z0-9-]+")) throw LessonProblem.invalid("checks.rules.name", "Неверное имя заголовка");
                    if (expectValue(rule) && (!rule.get("value").isTextual() || rule.get("value").asText().length() > 1024)) {
                        throw LessonProblem.invalid("checks.rules.value", "Для заголовка ожидается текст");
                    }
                }
                case "response_json" -> {
                    keys(rule, "checks.rules", "type", "stepId", "occurrence", "responsePointer", "operator", "value");
                    selector(rule, steps);
                    pointer(rule.get("responsePointer"));
                    expectValue(rule);
                }
                case "response_field_equal" -> {
                    keys(rule, "checks.rules", "type", "left", "right");
                    for (String side : Set.of("left", "right")) {
                        var field = rule.get(side);
                        keys(field, "checks.rules." + side, "stepId", "occurrence", "responsePointer");
                        selector(field, steps);
                        pointer(field.get("responsePointer"));
                    }
                }
                case "intentional_calls" -> {
                    keys(rule, "checks.rules", "type", "method", "path", "minimum", "stepId", "expectedStatus");
                    choice(rule.get("method"), "checks.rules.method", METHODS);
                    route(string(rule.get("path"), "checks.rules.path", 200), "checks.rules.path");
                    number(rule.get("minimum"), "checks.rules.minimum", 1, 100);
                    if (rule.has("stepId")) step(rule.get("stepId"), steps);
                    if (rule.has("expectedStatus")) number(rule.get("expectedStatus"), "checks.rules.expectedStatus", 100, 599);
                }
                case "same_idempotency_pair" -> keys(rule, "checks.rules", "type");
                case "created_resources" -> {
                    keys(rule, "checks.rules", "type", "count");
                    number(rule.get("count"), "checks.rules.count", 0, 1000);
                }
                default -> throw LessonProblem.invalid("checks.rules.type", "Критерий пока недоступен для applications@1");
            }
        }
    }

    private static void selector(JsonNode value, Set<String> steps) {
        step(value.get("stepId"), steps);
        if (value.has("occurrence")) choice(value.get("occurrence"), "occurrence", Set.of("first", "last"));
    }

    private static boolean expectValue(JsonNode rule) {
        boolean equals = "equals".equals(choice(rule.get("operator"), "checks.rules.operator", Set.of("exists", "equals")));
        if (equals != rule.has("value")) throw LessonProblem.invalid("checks.rules.value", "Значение требуется только для equals");
        return equals;
    }

    private static void pointer(JsonNode value) {
        if (value == null || !value.isTextual() || value.asText().length() > 300
                || !value.asText().matches("(?:/(?:[^~/]|~[01])*)*")) {
            throw LessonProblem.invalid("checks.rules.responsePointer", "Ожидается указатель RFC 6901");
        }
    }

    /** Проверяет принадлежность шага закреплённому упражнению. */
    public void requireStep(JsonNode value, JsonNode config) {
        var steps = new HashSet<String>();
        config.get("steps").forEach(node -> steps.add(node.path("id").asText()));
        step(value, steps);
    }

    private static void step(JsonNode value, Set<String> steps) {
        if (!steps.contains(token(value, "stepId"))) throw LessonProblem.invalid("stepId", "Нет такого шага");
    }

    private static String token(JsonNode value, String path) {
        String id = string(value, path, 50);
        if (!id.matches("[A-Za-z0-9_-]+")) throw LessonProblem.invalid(path, "Ожидается ID шага");
        return id;
    }

    private static String choice(JsonNode value, String path, Set<String> values) {
        String item = string(value, path, 100);
        if (!values.contains(item)) throw LessonProblem.invalid(path, "Неизвестное или запрещённое значение");
        return item;
    }

    private static void number(JsonNode value, String field, int min, int max) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() < min || value.intValue() > max) throw LessonProblem.invalid(field, "Проверьте целое число");
    }

    private static JsonNode array(JsonNode value, String path, int limit) {
        if (value == null || !value.isArray() || value.size() > limit) throw LessonProblem.invalid(path, "Ожидается ограниченный массив");
        return value;
    }
}
