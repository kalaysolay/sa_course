package ru.analystgym.labs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.QuizAnswers;
import ru.analystgym.content.QuizDefinition;

class QuizGraderTest {
    private final QuizAnswers parser = new QuizAnswers(30, 10);
    private final QuizGrader grader = new QuizGrader(parser);
    private final UUID firstOption = UUID.randomUUID();
    private final UUID secondOption = UUID.randomUUID();
    private final UUID thirdOption = UUID.randomUUID();
    private final UUID firstQuestion = UUID.randomUUID();
    private final UUID secondQuestion = UUID.randomUUID();
    private final UUID thirdQuestion = UUID.randomUUID();

    /** Два из трёх отображаются как 66,67%, а целочисленное сравнение не достигает порога 67. */
    @Test
    void comparesExactScoreDespiteDisplayRounding() {
        var answers = Map.of(firstQuestion, Set.of(firstOption), secondQuestion, Set.of(secondOption, firstOption),
                thirdQuestion, Set.of(secondOption));

        var graded = grader.grade(quiz(67), answers);
        assertThat(graded.correctQuestions()).isEqualTo(2);
        assertThat(graded.totalQuestions()).isEqualTo(3);
        assertThat(graded.percent()).isEqualByComparingTo(new BigDecimal("66.67"));
        assertThat(graded.passed()).isFalse();
        assertThat(grader.grade(quiz(66), answers).passed()).isTrue();
        assertThat(graded.feedback().get(1).correctOptionIds()).containsExactly(firstOption, secondOption);
        assertThat(graded.feedback().get(1).explanation()).isEqualTo("Объяснение");
    }

    /** Лишний допустимый вариант в multiple даёт ноль за вопрос, single с двумя не принимается. */
    @Test
    void gradesExactMultipleSetAndRejectsMalformedSingle() {
        var extra = Map.of(firstQuestion, Set.of(firstOption),
                secondQuestion, Set.of(firstOption, secondOption, thirdOption), thirdQuestion, Set.of(firstOption));
        assertThat(grader.grade(quiz(100), extra).feedback().get(1).correct()).isFalse();
        assertThatThrownBy(() -> grader.grade(quiz(100), Map.of(firstQuestion, Set.of(firstOption, secondOption),
                secondQuestion, Set.of(firstOption, secondOption), thirdQuestion, Set.of(firstOption))))
                .isInstanceOf(LessonProblem.class)
                .hasMessageContaining("один вариант");
    }

    /** Частичный набор годится для черновика, а в попытке требуется ответ на каждый вопрос. */
    @Test
    void rejectsIncompleteAttemptAndUnknownChoices() throws Exception {
        var partial = Map.of(firstQuestion, Set.of(firstOption));
        var json = new ObjectMapper();
        var payload = json.readTree("""
                [{"questionId":"%s","optionIds":["%s"]}]
                """.formatted(firstQuestion, firstOption));
        assertThat(parser.draft(payload, quiz(100).publicQuiz())).isEqualTo(partial);
        assertThatThrownBy(() -> grader.grade(quiz(100), partial))
                .isInstanceOf(LessonProblem.class)
                .hasMessageContaining("все вопросы");
        assertThatThrownBy(() -> grader.grade(quiz(100), Map.of(firstQuestion, Set.of(UUID.randomUUID()))))
                .isInstanceOf(LessonProblem.class)
                .hasMessageContaining("не принадлежит");
    }

    /** Повтор варианта в JSON не превращается в корректное множество на сервере. */
    @Test
    void rejectsDuplicateIdsInWireAnswers() throws Exception {
        var json = new ObjectMapper();
        var duplicate = json.readTree("""
                [{"questionId":"%s","optionIds":["%s","%s"]}]
                """.formatted(firstQuestion, firstOption, firstOption));
        assertThatThrownBy(() -> grader.answers(duplicate))
                .isInstanceOf(LessonProblem.class)
                .hasMessageContaining("уже выбран");
    }

    private QuizDefinition quiz(int threshold) {
        var options = List.of(new QuizDefinition.Option(firstOption, "Первый"),
                new QuizDefinition.Option(secondOption, "Второй"), new QuizDefinition.Option(thirdOption, "Третий"));
        return new QuizDefinition("Контрольный вопрос", "", threshold, List.of(
                question(firstQuestion, "single", options, List.of(firstOption)),
                question(secondQuestion, "multiple", options, List.of(firstOption, secondOption)),
                question(thirdQuestion, "single", options, List.of(firstOption))));
    }

    private static QuizDefinition.Question question(UUID id, String type, List<QuizDefinition.Option> options,
                                                      List<UUID> correct) {
        return new QuizDefinition.Question(id, type, "Выберите верный ответ", options, correct, "Объяснение");
    }
}
