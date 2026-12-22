package ru.analystgym.labs;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class RestRulesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RestRules rules = new RestRules(json);

    /** Ученик получает фразу автора к каждому условию; без фразы остаётся понятная общая подсказка по виду проверки. */
    @Test
    void returnsAuthorMessageOrReadableDefault() throws Exception {
        var checks = json.readTree("""
                {"kind":"rest_state","rules":[
                  {"type":"response_status","stepId":"list","status":200,"message":"Сервер должен ответить кодом 200"},
                  {"type":"response_json","stepId":"list","responsePointer":"/total","operator":"equals","value":3,
                   "message":"Фильтр должен найти три заявки"},
                  {"type":"response_json","stepId":"list","responsePointer":"/page","operator":"equals","value":1}]}
                """);
        var state = json.readTree("{\"applications\":[]}");
        var response = json.readTree("""
                {"httpStatus":200,"headers":[],"body":{"mediaType":"application/json","text":"{\\"total\\":2,\\"page\\":2}"}}
                """);

        var verdict = rules.check(checks, state, state, List.of(new RestRules.Entry("list", json.createObjectNode(), response)));

        assertThat(verdict.outcome()).isEqualTo("incorrect");
        assertThat(verdict.feedback()).extracting(RestRules.Criterion::state).containsExactly("passed", "failed", "failed");
        assertThat(verdict.feedback()).extracting(RestRules.Criterion::message).containsExactly(
                "Сервер должен ответить кодом 200", "Фильтр должен найти три заявки", "Проверьте данные в ответе сервера");
    }
}
