package ru.analystgym.content;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.string;
import static ru.analystgym.content.LessonDocuments.uuid;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Строго разбирает authorConfig и проверяет готовность к фиксации редакции. */
@Component
public class QuizSchema {
    private final int maxQuestions;
    private final int maxOptions;
    private final int maxText;

    /** Подключает общие пределы количества вопросов, вариантов и текста. */
    public QuizSchema(@Value("${content.quizzes.max-questions:30}") int maxQuestions,
                      @Value("${content.quizzes.max-options:10}") int maxOptions,
                      @Value("${content.quizzes.max-text-chars:50000}") int maxText) {
        if (maxQuestions < 1 || maxOptions < 2 || maxText < 1) {
            throw new IllegalArgumentException("Несогласованные лимиты content.quizzes");
        }
        this.maxQuestions = maxQuestions;
        this.maxOptions = maxOptions;
        this.maxText = maxText;
    }

    /** Черновик может быть неполным. Все сохранённые ссылки и типы при этом корректны. */
    public QuizDefinition parseDraft(JsonNode config) {
        String path = "authorConfig";
        keys(config, path, "title", "instructions", "passingPercent", "questions");
        String title = string(config.get("title"), path + ".title", 240).strip();
        String instructions = text(config, "instructions", path, maxText);
        var threshold = config.path("passingPercent");
        if (!threshold.isIntegralNumber() || !threshold.canConvertToInt()
                || threshold.intValue() < 1 || threshold.intValue() > 100) {
            throw LessonProblem.invalid(path + ".passingPercent", "Укажите целое число от 1 до 100");
        }
        var questions = array(config.get("questions"), path + ".questions", maxQuestions);
        var ids = new HashSet<UUID>();
        var parsed = new ArrayList<QuizDefinition.Question>();
        for (int i = 0; i < questions.size(); i++) {
            String questionPath = path + ".questions[" + i + "]";
            var question = question(questions.get(i), questionPath);
            if (!ids.add(question.id())) {
                throw LessonProblem.invalid(questionPath + ".id", "Идентификатор вопроса повторяется");
            }
            parsed.add(question);
        }
        return new QuizDefinition(title, instructions, threshold.intValue(), parsed);
    }

    /** Проверяет содержательные минимумы теста перед фиксацией редакции. */
    public void requireComplete(QuizDefinition quiz) {
        if (quiz.questions().isEmpty()) {
            throw LessonProblem.invalid("authorConfig.questions", "Добавьте хотя бы один вопрос");
        }
        for (int i = 0; i < quiz.questions().size(); i++) {
            var question = quiz.questions().get(i);
            String path = "authorConfig.questions[" + i + "]";
            if (question.prompt().isBlank()) {
                throw LessonProblem.invalid(path + ".prompt", "Укажите формулировку вопроса");
            }
            if (question.options().size() < 2) {
                throw LessonProblem.invalid(path + ".options", "Добавьте не менее двух вариантов");
            }
            for (int j = 0; j < question.options().size(); j++) {
                if (question.options().get(j).text().isBlank()) {
                    throw LessonProblem.invalid(path + ".options[" + j + "].text", "Укажите текст варианта");
                }
            }
            if (question.correctOptionIds().isEmpty()) {
                throw LessonProblem.invalid(path + ".correctOptionIds", "Отметьте правильный ответ");
            }
            if (question.explanation().isBlank()) {
                throw LessonProblem.invalid(path + ".explanation", "Добавьте объяснение");
            }
        }
    }

    private QuizDefinition.Question question(JsonNode node, String path) {
        keys(node, path, "id", "type", "prompt", "options", "correctOptionIds", "explanation");
        UUID id = uuid(node.get("id"), path + ".id");
        String type = string(node.get("type"), path + ".type", 8);
        if (!type.equals("single") && !type.equals("multiple")) {
            throw LessonProblem.invalid(path + ".type", "Выберите single или multiple");
        }
        String prompt = text(node, "prompt", path, maxText);
        String explanation = text(node, "explanation", path, maxText);
        var options = array(node.get("options"), path + ".options", maxOptions);
        var optionIds = new HashSet<UUID>();
        var parsedOptions = new ArrayList<QuizDefinition.Option>();
        for (int i = 0; i < options.size(); i++) {
            String optionPath = path + ".options[" + i + "]";
            var option = options.get(i);
            keys(option, optionPath, "id", "text");
            UUID optionId = uuid(option.get("id"), optionPath + ".id");
            if (!optionIds.add(optionId)) {
                throw LessonProblem.invalid(optionPath + ".id", "Идентификатор варианта повторяется");
            }
            parsedOptions.add(new QuizDefinition.Option(optionId, text(option, "text", optionPath, maxText)));
        }
        var correctPath = path + ".correctOptionIds";
        var correct = array(node.get("correctOptionIds"), correctPath, type.equals("single") ? 1 : options.size());
        var selected = new HashSet<UUID>();
        var correctIds = new ArrayList<UUID>();
        for (int i = 0; i < correct.size(); i++) {
            String itemPath = correctPath + "[" + i + "]";
            UUID correctId = uuid(correct.get(i), itemPath);
            if (!optionIds.contains(correctId) || !selected.add(correctId)) {
                throw LessonProblem.invalid(itemPath, "Укажите уникальный вариант этого вопроса");
            }
            correctIds.add(correctId);
        }
        return new QuizDefinition.Question(id, type, prompt, parsedOptions, correctIds, explanation);
    }

    private static JsonNode array(JsonNode node, String path, int max) {
        if (node == null || !node.isArray() || node.size() > max) {
            throw LessonProblem.invalid(path, "Ожидается массив до " + max + " элементов");
        }
        return node;
    }

    private static String text(JsonNode node, String field, String path, int max) {
        var value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().length() > max) {
            throw LessonProblem.invalid(path + "." + field, "Ожидается строка до " + max + " символов");
        }
        return value.textValue();
    }
}
