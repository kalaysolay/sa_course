package ru.analystgym.content;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;

/** Выдаваемый в браузер документ без закрытых проверок и ссылок библиотеки. */
public record PublicLessonDocument(int schemaVersion, UUID lessonId, List<Block> blocks) {
    /** Поля блоков, разрешённые в ученическом и редакционном предпросмотре. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Block(UUID id, String type, String section, JsonNode content, Boolean required,
                        QuizDefinition.PublicQuiz quiz, RestDefinition.PublicRest rest) { }
}
