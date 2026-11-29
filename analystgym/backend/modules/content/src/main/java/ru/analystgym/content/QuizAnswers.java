package ru.analystgym.content;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.uuid;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Читает ученические ответы и сверяет их с доступной ученику структурой теста. */
@Component
public class QuizAnswers {
    private final int maxQuestions;
    private final int maxOptions;

    /** Применяет те же границы, что и схема библиотеки тестов. */
    public QuizAnswers(@Value("${content.quizzes.max-questions:30}") int maxQuestions,
                       @Value("${content.quizzes.max-options:10}") int maxOptions) {
        this.maxQuestions = maxQuestions;
        this.maxOptions = maxOptions;
    }

    /** Извлекает список ответов на проверку без клиентской оценки. */
    public Map<UUID, Set<UUID>> submitted(JsonNode node) {
        return read(node, false);
    }

    /** Извлекает и валидирует ещё не завершённый ответ, привязанный к редакции теста. */
    public Map<UUID, Set<UUID>> draft(JsonNode node, QuizDefinition.PublicQuiz quiz) {
        var answers = read(node, true);
        validate(quiz, answers, true);
        return answers;
    }

    /** Требует полный набор допустимых ответов на вопросы этой редакции. */
    public void requireComplete(QuizDefinition.PublicQuiz quiz, Map<UUID, Set<UUID>> answers) {
        validate(quiz, answers, false);
    }

    private Map<UUID, Set<UUID>> read(JsonNode node, boolean allowEmpty) {
        if (node == null || !node.isArray() || node.size() > maxQuestions || (!allowEmpty && node.isEmpty())) {
            throw LessonProblem.invalid("answers", "Укажите список ответов");
        }
        var answers = new HashMap<UUID, Set<UUID>>();
        for (int i = 0; i < node.size(); i++) {
            var answer = node.get(i);
            String path = "answers[" + i + "]";
            keys(answer, path, "questionId", "optionIds");
            UUID question = uuid(answer.get("questionId"), path + ".questionId");
            var options = answer.path("optionIds");
            if (!options.isArray() || options.size() > maxOptions || (!allowEmpty && options.isEmpty())) {
                throw LessonProblem.invalid(path + ".optionIds", "Укажите допустимое число выбранных вариантов");
            }
            var ids = new HashSet<UUID>();
            for (int j = 0; j < options.size(); j++) {
                String optionPath = path + ".optionIds[" + j + "]";
                if (!ids.add(uuid(options.get(j), optionPath))) {
                    throw LessonProblem.invalid(optionPath, "Этот вариант уже выбран");
                }
            }
            if (answers.putIfAbsent(question, Set.copyOf(ids)) != null) {
                throw LessonProblem.invalid(path + ".questionId", "Ответ на этот вопрос уже указан");
            }
        }
        return Map.copyOf(answers);
    }

    private static void validate(QuizDefinition.PublicQuiz quiz, Map<UUID, Set<UUID>> answers, boolean draft) {
        var questionIds = new HashSet<UUID>();
        for (var question : quiz.questions()) {
            questionIds.add(question.id());
            var chosen = answers.get(question.id());
            if (chosen == null || chosen.isEmpty()) {
                if (!draft) {
                    throw LessonProblem.invalid("answers", "Ответьте на все вопросы теста");
                }
                continue;
            }
            var allowed = new HashSet<UUID>();
            for (var option : question.options()) {
                allowed.add(option.id());
            }
            if (!allowed.containsAll(chosen)) {
                throw LessonProblem.invalid("answers", "Выбранный вариант не принадлежит вопросу");
            }
            if (question.type().equals("single") && chosen.size() > 1) {
                throw LessonProblem.invalid("answers", "Для вопроса с одним ответом выберите один вариант");
            }
        }
        if (!questionIds.containsAll(answers.keySet())) {
            throw LessonProblem.invalid("answers", "Ответ содержит вопрос из другого теста");
        }
    }
}
