package ru.analystgym.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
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
