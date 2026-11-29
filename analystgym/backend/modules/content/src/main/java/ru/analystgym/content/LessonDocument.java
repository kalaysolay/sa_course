package ru.analystgym.content;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

/** Блочный документ. Позиция в массиве не меняет идентификатор размещения. */
public record LessonDocument(int schemaVersion, UUID lessonId, List<Block> blocks) {
    /** Данные обычного блока или ссылка на неизменяемую редакцию задания. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Block(UUID id, String type, String section, JsonNode content,
                        Boolean required, UUID activityRevisionId) {
    }

    /** Копия урока получает новые IDs и сохраняет явные ссылки на редакции. */
    public LessonDocument copyTo(UUID newLessonId, UnaryOperator<UUID> activity) {
        return new LessonDocument(schemaVersion, newLessonId, blocks.stream()
                .map(block -> new Block(UUID.randomUUID(), block.type(), block.section(),
                        block.content(), block.required(), block.activityRevisionId() == null
                        ? null : activity.apply(block.activityRevisionId())))
                .toList());
    }
}
