package ru.analystgym.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

/** Граница между учебной ошибкой адреса и выходом из локального HTTP-контура. */
class RestDefinitionTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RestDefinition schema = new RestDefinition(131072);

    /** Опечатки и неизвестные ресурсы должны дойти до API, чтобы ученик получил настоящий 404. */
    @Test
    void acceptsUnknownLocalPaths() throws Exception {
        for (String path : new String[]{"/tokenы", "/tokens", "/missing/resource", "/", "/token%D1%8B"}) {
            assertThat(schema.learnerRequest(request(path), config(), "none").path("path").asText()).isEqualTo(path);
        }
    }

    /** Внешние адреса, служебные пути и обход каталогов остаются недоступны даже при кодировании. */
    @Test
    void rejectsNonlocalAndControlPaths() throws Exception {
        for (String path : new String[]{"https://example.test/token", "//example.test/token", "/token?x=1", "/token#x",
                "/../token", "/%2e%2e/token", "/_control/credentials", "/%5Fcontrol/snapshot",
                "/x%2f..%2f_control/credentials", "/token%0a", "/token%5cfoo", "/token%ZZ"}) {
            assertThatThrownBy(() -> schema.learnerRequest(request(path), config(), "none")).isInstanceOf(LessonProblem.class);
        }
    }

    /** Запрет добавления строк держит и сервер: значение менять можно, состав строк нельзя, даже в обход формы. */
    @Test
    void fixedRowsAllowOnlyValueChanges() throws Exception {
        var config = config();
        config.putArray("editable").add("query");
        ((ObjectNode) config.get("starter")).set("query", rows("status", "NEW"));
        var changed = request("/token");
        changed.set("query", rows("status", "APPROVED"));
        var extended = request("/token");
        extended.set("query", rows("status", "NEW", "page", "1"));
        var renamed = request("/token");
        renamed.set("query", rows("state", "NEW"));

        // Без настройки прежние задания работают как раньше.
        for (var command : new ObjectNode[]{changed, extended, renamed}) schema.learnerRequest(command, config, "none");

        config.putArray("fixedRows").add("query");
        assertThat(schema.learnerRequest(changed, config, "none").at("/query/0/value").asText()).isEqualTo("APPROVED");
        for (var command : new ObjectNode[]{extended, renamed, request("/token")}) {
            assertThatThrownBy(() -> schema.learnerRequest(command, config, "none")).isInstanceOf(LessonProblem.class);
        }
    }

    /** Настройка блока важнее общей: первый запрос можно упростить, а следующий оставить свободным. */
    @Test
    void stepOverridesFixedRows() throws Exception {
        var config = config();
        config.putArray("fixedRows").add("query").add("headers");
        var steps = config.putArray("steps");
        steps.addObject().put("id", "simple");
        steps.addObject().put("id", "free").putArray("fixedRows");
        assertThat(schema.forStep(config, json.getNodeFactory().textNode("simple")).path("fixedRows")).hasSize(2);
        assertThat(schema.forStep(config, json.getNodeFactory().textNode("free")).path("fixedRows")).isEmpty();
    }

    /** Формат вне списка автора сервер не принимает даже в обход формы, а без списка доступны прежние форматы. */
    @Test
    void bodyModesLimitLearnerFormats() throws Exception {
        var config = config();
        config.putArray("editable").add("body");
        var text = request("/token");
        text.putObject("body").put("mode", "raw").put("mediaType", "application/json").put("text", "{}");
        assertThat(schema.publicView(config).bodyModes()).hasSize(4);
        schema.learnerRequest(text, config, "none");

        config.putArray("bodyModes").add("none");
        assertThat(schema.publicView(config).bodyModes()).hasSize(1);
        schema.learnerRequest(request("/token"), config, "none");
        assertThatThrownBy(() -> schema.learnerRequest(text, config, "none")).isInstanceOf(LessonProblem.class);

        config.putArray("steps").addObject().put("id", "text").putArray("bodyModes").add("raw");
        schema.learnerRequest(text, schema.forStep(config, json.getNodeFactory().textNode("text")), "none");
    }

    /** Автор сразу узнаёт об ошибке в форматах тела и фразах условий, а не ученик при отправке. */
    @Test
    void validatesBodyModesAndMessages() throws Exception {
        var config = config();
        config.put("kind", "rest").put("title", "Токен").put("instructions", "Получите токен").put("trainingAuth", "none")
                .put("fixtureRevisionId", "30000000-0000-4000-8000-000000000001");
        config.putObject("template").put("id", "applications").put("version", 1);
        config.putArray("steps").addObject().put("id", "one").put("instruction", "Отправьте запрос");
        config.putArray("hints");
        config.putArray("referenceActions").addObject().put("stepId", "one").put("authSource", "none").put("requestSource", "starter");
        config.putObject("checks").put("kind", "rest_state").putArray("rules").addObject()
                .put("type", "response_status").put("stepId", "one").put("status", 200);
        schema.validate(config);
        // Фраза для ученика необязательна, но пустая строка вместо подсказки недопустима.
        var rule = (ObjectNode) config.at("/checks/rules/0");
        rule.put("message", "Сервер должен ответить кодом 200");
        schema.validate(config);
        assertThat(rule.has("message")).isTrue();
        rule.put("message", " ");
        assertThatThrownBy(() -> schema.validate(config)).isInstanceOf(LessonProblem.class);
        rule.remove("message");
        config.putArray("bodyModes").add("none").add("raw");
        schema.validate(config);
        for (String[] modes : new String[][]{{}, {"xml"}, {"none", "none"}, {"raw"}}) {
            var list = config.putArray("bodyModes");
            for (String mode : modes) list.add(mode);
            assertThatThrownBy(() -> schema.validate(config)).isInstanceOf(LessonProblem.class);
        }
    }

    private ArrayNode rows(String... pairs) {
        var result = json.createArrayNode();
        for (int index = 0; index < pairs.length; index += 2) {
            result.addObject().put("name", pairs[index]).put("value", pairs[index + 1]).put("enabled", true);
        }
        return result;
    }

    private ObjectNode request(String path) throws Exception {
        return ((ObjectNode) json.readTree("""
                {"kind":"rest","method":"POST","path":"/token","query":[],"headers":[],"body":{"mode":"none"}}
                """)).put("path", path);
    }

    private ObjectNode config() throws Exception {
        return (ObjectNode) json.readTree("""
                {"starter":{"method":"POST","pathTemplate":"/token","pathParameters":[],"query":[],"headers":[],"body":{"mode":"none"}},
                 "editable":["path"]}
                """);
    }
}
