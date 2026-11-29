package ru.analystgym.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

class QuizSchemaTest {
    private final ObjectMapper json = new ObjectMapper();
    private final QuizSchema schema = new QuizSchema(30, 10, 50000);

    /** Ученическая выдача сохраняет вопрос и варианты и исключает закрытые поля. */
    @Test
    void projectsAnAllowlistedLearnerDto() throws Exception {
        var definition = schema.parseDraft(quiz());
        schema.requireComplete(definition);
        var response = json.readTree(json.writeValueAsBytes(definition.publicQuiz()));

        assertThat(response.path("passingPercent").asInt()).isEqualTo(67);
        var question = response.path("questions").path(0);
        assertThat(question.path("options").size()).isEqualTo(2);
        assertThat(question.path("prompt").asText()).isEqualTo("Какой ответ верный?");
        assertThat(question.has("correctOptionIds")).isFalse();
        assertThat(question.has("explanation")).isFalse();
        assertThat(json.writeValueAsString(definition)).contains("Закрытое объяснение");
    }

    /** Незавершённое состояние сохраняется как черновик и блокирует закрепление. */
    @Test
    void permitsIncompleteDraftButRejectsPublication() throws Exception {
        ObjectNode body = quiz();
        ((ObjectNode) body.path("questions").path(0)).put("explanation", "");
        var draft = schema.parseDraft(body);

        assertThatThrownBy(() -> schema.requireComplete(draft))
                .isInstanceOfSatisfying(LessonProblem.class, problem ->
                        assertThat(problem.fields()).extracting(LessonProblem.Field::path)
                                .containsExactly("authorConfig.questions[0].explanation"));
    }

    /** Неизвестные поля и выбор вариантов из другого вопроса отклоняются при сохранении. */
    @Test
    void rejectsUnknownFieldsAndDanglingAnswerReferences() throws Exception {
        var extra = quiz().put("durationSeconds", 5);
        assertThatThrownBy(() -> schema.parseDraft(extra))
                .isInstanceOfSatisfying(LessonProblem.class, problem ->
                        assertThat(problem.fields()).extracting(LessonProblem.Field::path)
                                .containsExactly("authorConfig.durationSeconds"));

        var missing = quiz();
        var question = (ObjectNode) missing.path("questions").path(0);
        question.putArray("correctOptionIds").add("30000000-0000-4000-8000-000000000003");
        assertThatThrownBy(() -> schema.parseDraft(missing))
                .isInstanceOfSatisfying(LessonProblem.class, problem ->
                        assertThat(problem.fields()).extracting(LessonProblem.Field::path)
                                .containsExactly("authorConfig.questions[0].correctOptionIds[0]"));
    }

    private ObjectNode quiz() throws Exception {
        return (ObjectNode) json.readTree("""
                {
                  "title":"Проверка понимания",
                  "instructions":"Выберите вариант",
                  "passingPercent":67,
                  "questions":[{
                    "id":"20000000-0000-4000-8000-000000000001",
                    "type":"single",
                    "prompt":"Какой ответ верный?",
                    "options":[
                      {"id":"30000000-0000-4000-8000-000000000001","text":"Первый"},
                      {"id":"30000000-0000-4000-8000-000000000002","text":"Второй"}
                    ],
                    "correctOptionIds":["30000000-0000-4000-8000-000000000001"],
                    "explanation":"Закрытое объяснение"
                  }]
                }
                """);
    }
}
