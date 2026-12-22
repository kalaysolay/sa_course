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
