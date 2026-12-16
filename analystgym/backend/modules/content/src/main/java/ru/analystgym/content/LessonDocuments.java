package ru.analystgym.content;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Проверяет формат авторского документа и собирает точные ссылки на медиа. */
@Component
public class LessonDocuments {
    private static final Set<String> SECTIONS = Set.of("lecture", "tests", "practice", "materials");
    private final int maxBlocks;
    private final int maxText;
    private final QuizActivities quizzes;
    private final RestExercises rest;
    private final RestDefinition restSchema;

    public LessonDocuments(@Value("${content.lessons.max-blocks:100}") int maxBlocks,
                           @Value("${content.lessons.max-text-chars:50000}") int maxText,
                           QuizActivities quizzes, RestExercises rest, RestDefinition restSchema) {
        this.maxBlocks = maxBlocks;
        this.maxText = maxText;
        this.quizzes = quizzes;
        this.rest = rest;
        this.restSchema = restSchema;
    }

    /** Строго разбирает документ указанного урока. Редактор может сохранить пустой черновик. */
    public LessonDocument parse(UUID lessonId, JsonNode data) {
        keys(data, "document", "schemaVersion", "lessonId", "blocks");
        var schema = data.path("schemaVersion");
        if (!schema.isIntegralNumber() || !schema.canConvertToInt() || schema.intValue() != 1) {
            throw LessonProblem.invalid("document.schemaVersion", "Поддерживается версия 1");
        }
        if (!lessonId.equals(uuid(data.get("lessonId"), "document.lessonId"))) {
            throw LessonProblem.invalid("document.lessonId", "Документ принадлежит другому уроку");
        }
        var blocks = data.path("blocks");
        if (!blocks.isArray() || blocks.size() > maxBlocks) {
            throw LessonProblem.invalid("document.blocks", "Ожидается массив, не более " + maxBlocks + " блоков");
        }
        var result = new ArrayList<LessonDocument.Block>();
        var ids = new HashSet<UUID>();
        for (int index = 0; index < blocks.size(); index++) {
            var block = blocks.get(index);
            var path = "document.blocks[" + index + "]";
            keys(block, path, "id", "type", "section", "content", "required", "activityRevisionId");
            UUID id = uuid(block.get("id"), path + ".id");
            if (!ids.add(id)) {
                throw LessonProblem.invalid(path + ".id", "Идентификатор размещения уже используется");
            }
            var type = string(block.get("type"), path + ".type", 30);
            var section = string(block.get("section"), path + ".section", 30);
            if (!SECTIONS.contains(section)) {
                throw LessonProblem.invalid(path + ".section", "Неизвестная секция");
            }
            if ("quiz".equals(type) || "lab.rest".equals(type)) {
                String sectionForType = "quiz".equals(type) ? "tests" : "practice";
                if (block.has("content") || !block.path("required").isBoolean()
                        || !Set.of("lecture", sectionForType).contains(section)) {
                    throw LessonProblem.invalid(path, "Укажите редакцию, обязательность и допустимый раздел задания");
                }
                UUID revision = uuid(block.get("activityRevisionId"), path + ".activityRevisionId");
                result.add(new LessonDocument.Block(id, type, section, null, block.get("required").booleanValue(), revision));
                continue;
            }
            if (block.has("required") || block.has("activityRevisionId")) {
                throw LessonProblem.invalid(path, "Поля задания недоступны для этого блока");
            }
            var content = block.get("content");
            if (!Set.of("text", "callout", "table", "image", "video", "material").contains(type)) {
                throw LessonProblem.invalid(path + ".type", "Неизвестный тип блока");
            }
            validateContent(type, content, path + ".content");
            result.add(new LessonDocument.Block(id, type, section, content.deepCopy(), null, null));
        }
        return new LessonDocument(1, lessonId, List.copyOf(result));
    }

    /** Компилирует только разрешённые поля определения задания. */
    public PublicLessonDocument publicView(LessonDocument lesson) {
        return new PublicLessonDocument(lesson.schemaVersion(), lesson.lessonId(), lesson.blocks().stream().map(block ->
                new PublicLessonDocument.Block(block.id(), block.type(), block.section(), block.content(), block.required(),
                        "quiz".equals(block.type()) ? quizzes.getRevision(block.activityRevisionId()).publicQuiz() : null,
                        "lab.rest".equals(block.type()) ? restSchema.publicView(rest.revision(block.activityRevisionId()).authorConfig()) : null))
                .toList());
    }

    private void validateContent(String type, JsonNode content, String path) {
        switch (type) {
            case "text" -> {
                keys(content, path, "format", "source", "doc");
                String format = string(content.get("format"), path + ".format", 20);
                if ("richtext".equals(format)) {
                    if (content.has("source")) throw LessonProblem.invalid(path + ".source", "Используйте doc для визуального текста");
                    LessonRichText.validate(content.get("doc"), path + ".doc", maxText);
                } else if ("markdown".equals(format)) {
                    if (content.has("doc")) throw LessonProblem.invalid(path + ".doc", "Используйте source для Markdown");
                    string(content.get("source"), path + ".source", maxText);
                } else {
                    throw LessonProblem.invalid(path + ".format", "Поддерживается richtext или markdown");
                }
            }
            case "callout" -> {
                keys(content, path, "text", "style");
                string(content.get("text"), path + ".text", maxText);
                if (!Set.of("note", "tip", "warning", "info", "important").contains(
                        string(content.get("style"), path + ".style", 20))) {
                    throw LessonProblem.invalid(path + ".style", "Неизвестный стиль выделения");
                }
            }
            case "table" -> validateTable(content, path);
            case "image" -> {
                keys(content, path, "assetId", "alt", "caption", "presentation");
                uuid(content.get("assetId"), path + ".assetId");
                string(content.get("alt"), path + ".alt", 1000);
                optionalText(content, "caption", path, 1000);
                validateImagePresentation(content, path);
            }
            case "video" -> {
                keys(content, path, "assetId", "caption", "transcript", "posterAssetId", "captionsAssetId");
                uuid(content.get("assetId"), path + ".assetId");
                string(content.get("transcript"), path + ".transcript", maxText);
                optionalText(content, "caption", path, 1000);
                for (String field : List.of("posterAssetId", "captionsAssetId")) {
                    if (content.has(field)) uuid(content.get(field), path + "." + field);
                }
            }
            case "material" -> {
                keys(content, path, "assetId", "httpsUrl", "title");
                string(content.get("title"), path + ".title", 240);
                if (content.has("assetId") == content.has("httpsUrl")) {
                    throw LessonProblem.invalid(path, "Укажите один файл или одну HTTPS-ссылку");
                }
                if (content.has("assetId")) uuid(content.get("assetId"), path + ".assetId");
                else validateUrl(string(content.get("httpsUrl"), path + ".httpsUrl", 2048), path + ".httpsUrl");
            }
            default -> throw LessonProblem.invalid(path + ".type", "Неизвестный тип блока");
        }
    }

    /** Поддерживает расширенный просмотр диаграмм в блочном и визуальном тексте. */
    static void validateImagePresentation(JsonNode image, String path) {
        if (image.hasNonNull("presentation") && !"diagram".equals(image.path("presentation").asText())) {
            throw LessonProblem.invalid(path + ".presentation", "Неизвестный режим показа изображения");
        }
    }

    private void validateTable(JsonNode node, String path) {
        keys(node, path, "columns", "rows", "caption");
        optionalText(node, "caption", path, 1000);
        var columns = node.path("columns");
        var rows = node.path("rows");
        if (!columns.isArray() || columns.isEmpty() || columns.size() > 20) {
            throw LessonProblem.invalid(path + ".columns", "Укажите от 1 до 20 заголовков");
        }
        for (var title : columns) string(title, path + ".columns", 240);
        if (!rows.isArray() || rows.size() > 200) {
            throw LessonProblem.invalid(path + ".rows", "Укажите массив до 200 строк");
        }
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            var rowPath = path + ".rows[" + i + "]";
            if (!row.isArray() || row.size() != columns.size()) {
                throw LessonProblem.invalid(rowPath, "Число ячеек должно совпадать с числом заголовков");
            }
            for (var cell : row) {
                if (!cell.isTextual() || cell.textValue().length() > 1000) {
                    throw LessonProblem.invalid(rowPath, "Ячейка должна быть строкой до 1000 символов");
                }
            }
        }
    }

    static void validateUrl(String value, String path) {
        try {
            URI uri = URI.create(value);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null) {
                return;
            }
        } catch (IllegalArgumentException ignored) {
            // В ответе указываем поле без исходной строки URL.
        }
        throw LessonProblem.invalid(path, "Требуется корректная HTTPS-ссылка без учётных данных");
    }

    private static void optionalText(JsonNode object, String field, String path, int max) {
        var value = object.get(field);
        if (value != null && (!value.isTextual() || value.textValue().length() > max)) {
            throw LessonProblem.invalid(path + "." + field, "Ожидается строка до " + max + " символов");
        }
    }

    /** Проверяет точный набор допустимых полей объекта. */
    public static void keys(JsonNode node, String path, String... allowed) {
        if (node == null || !node.isObject()) throw LessonProblem.invalid(path, "Ожидается объект");
        var names = Set.of(allowed);
        node.fieldNames().forEachRemaining(name -> {
            if (!names.contains(name)) throw LessonProblem.invalid(path + "." + name, "Неизвестное поле");
        });
    }

    /** Извлекает UUID из строкового поля. */
    public static UUID uuid(JsonNode value, String path) {
        String raw = string(value, path, 36);
        try {
            var id = UUID.fromString(raw);
            if (id.toString().equalsIgnoreCase(raw)) return id;
        } catch (IllegalArgumentException ignored) {
            // Неканонические форматы UUID не принимаются.
        }
        throw LessonProblem.invalid(path, "Ожидается UUID");
    }

    /** Извлекает непустое текстовое поле. */
    public static String string(JsonNode value, String path, int max) {
        if (value == null || !value.isTextual() || value.textValue().isBlank() || value.textValue().length() > max) {
            throw LessonProblem.invalid(path, "Ожидается непустая строка до " + max + " символов");
        }
        return value.textValue();
    }

    /** Статическая ссылка на проверенный при публикации файл. */
    public record AssetRef(UUID id, String path, String... types) {
    }

    /** Возвращает имена полей и допустимые MIME для всех ссылок на файлы. */
    public List<AssetRef> assets(LessonDocument doc) {
        var refs = new ArrayList<AssetRef>();
        for (int i = 0; i < doc.blocks().size(); i++) {
            var block = doc.blocks().get(i);
            String path = "blocks[" + i + "].content.";
            switch (block.type()) {
                case "text" -> {
                    if ("richtext".equals(block.content().path("format").asText()))
                        LessonRichText.assets(block.content().path("doc"), path + "doc", refs);
                }
                case "image" -> asset(refs, block, path, "assetId", "image/png", "image/jpeg", "image/webp");
                case "video" -> {
                    asset(refs, block, path, "assetId", "video/mp4", "video/webm");
                    asset(refs, block, path, "posterAssetId", "image/png", "image/jpeg", "image/webp");
                    asset(refs, block, path, "captionsAssetId", "text/vtt");
                }
                case "material" -> asset(refs, block, path, "assetId");
                default -> { }
            }
        }
        return refs;
    }

    private static void asset(List<AssetRef> refs, LessonDocument.Block block, String path,
                              String field, String... types) {
        var value = block.content().get(field);
        if (value != null) refs.add(new AssetRef(UUID.fromString(value.textValue()), path + field, types));
    }
}
