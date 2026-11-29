package ru.analystgym.labs;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ru.analystgym.content.QuizAnswers;
import ru.analystgym.content.QuizDefinition;

/** Проверяет полный набор ответов по неизменяемой редакции теста. */
@Component
public class QuizGrader {
    private final QuizAnswers parser;

    /** Использует общие правила валидации ученических ответов. */
    public QuizGrader(QuizAnswers parser) {
        this.parser = parser;
    }

    /** Ответы и пояснение для одной отправленной попытки. */
    public record Feedback(UUID questionId, boolean correct, List<UUID> correctOptionIds, String explanation) {
        public Feedback {
            correctOptionIds = List.copyOf(correctOptionIds);
        }
    }

    /** Итог проверки. Округлённый процент используется только для показа. */
    public record Result(String outcome, int correctQuestions, int totalQuestions, BigDecimal percent, int passingPercent,
                         List<Feedback> feedback) {
        public Result {
            feedback = List.copyOf(feedback);
        }

        /** Точный результат прохождения по установленному порогу. */
        public boolean passed() {
            return "passed".equals(outcome);
        }
    }

    /** Строго читает список идентификаторов без повторов и клиентской оценки. */
    public Map<UUID, Set<UUID>> answers(JsonNode node) {
        return parser.submitted(node);
    }

    /** Сравнивает точные множества вариантов и считает долю правильных вопросов. */
    public Result grade(QuizDefinition quiz, Map<UUID, Set<UUID>> answers) {
        int total = quiz.questions().size();
        if (total < 1) {
            throw new IllegalStateException("Неизменяемая редакция теста пуста");
        }
        parser.requireComplete(quiz.publicQuiz(), answers);
        int correct = 0;
        var feedback = new ArrayList<Feedback>(total);
        for (var question : quiz.questions()) {
            var chosen = answers.get(question.id());
            boolean matches = Set.copyOf(question.correctOptionIds()).equals(chosen);
            if (matches) {
                correct++;
            }
            feedback.add(new Feedback(question.id(), matches, question.correctOptionIds(), question.explanation()));
        }
        long numerator = 100L * correct;
        boolean passed = numerator >= (long) quiz.passingPercent() * total;
        var percent = BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        return new Result(passed ? "passed" : "incorrect", correct, total, percent, quiz.passingPercent(), feedback);
    }

}
