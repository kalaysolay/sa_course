package ru.analystgym.content;

import java.util.List;
import java.util.UUID;

/** Авторское определение теста с ответами и объяснениями. */
public record QuizDefinition(String title, String instructions, int passingPercent, List<Question> questions) {
    public QuizDefinition {
        questions = List.copyOf(questions);
    }

    /** Вопрос и закрытая часть его проверки. */
    public record Question(UUID id, String type, String prompt, List<Option> options,
                           List<UUID> correctOptionIds, String explanation) {
        public Question {
            options = List.copyOf(options);
            correctOptionIds = List.copyOf(correctOptionIds);
        }
    }

    /** Вариант ответа в исходном порядке автора. */
    public record Option(UUID id, String text) {
    }

    /** Ученическое представление с явным списком разрешённых полей. */
    public record PublicQuiz(String title, String instructions, int passingPercent, List<PublicQuestion> questions) {
        public PublicQuiz {
            questions = List.copyOf(questions);
        }
    }

    /** Данные вопроса, выдаваемые до отправки проверки. */
    public record PublicQuestion(UUID id, String type, String prompt, List<Option> options) {
        public PublicQuestion {
            options = List.copyOf(options);
        }
    }

    /** Собирает ученический DTO, пригодный и для публичного превью. */
    public PublicQuiz publicQuiz() {
        return new PublicQuiz(title, instructions, passingPercent, questions.stream()
                .map(question -> new PublicQuestion(question.id(), question.type(), question.prompt(), question.options()))
                .toList());
    }
}
