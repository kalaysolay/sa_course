package ru.analystgym.content;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Проверяет визуальный документ по закрытой схеме, без HTML и произвольных URL медиа. */
final class LessonRichText {
    private static final Set<String> INLINE = Set.of("text", "hardBreak");
    private static final Set<String> BLOCK = Set.of("paragraph", "heading", "bulletList", "orderedList", "blockquote",
            "codeBlock", "horizontalRule", "callout", "table", "mediaImage", "mediaVideo");
    private final int maxText;
    private int count;
    private int textLength;

    private LessonRichText(int maxText) { this.maxText = maxText; }

    /** Ограничивает глубину, размер, поля узлов и допустимые сочетания дочерних элементов. */
    static void validate(JsonNode doc, String path, int maxText) {
        var validator = new LessonRichText(maxText);
        validator.node(doc, path, 0, Set.of("doc"));
        if (validator.textLength > maxText) throw LessonProblem.invalid(path, "Слишком большой текст урока");
    }

    private void node(JsonNode node, String path, int depth, Set<String> allowed) {
        if (depth > 24 || ++count > 10000) throw LessonProblem.invalid(path, "Слишком сложная структура текста");
        LessonDocuments.keys(node, path, "type", "attrs", "content", "text", "marks");
        String type = LessonDocuments.string(node.get("type"), path + ".type", 30);
        if (!allowed.contains(type)) throw LessonProblem.invalid(path + ".type", "Недопустимый элемент текста");
        var attrs = node.get("attrs");
        Set<String> children = switch (type) {
            case "doc", "blockquote", "callout", "listItem" -> BLOCK;
            case "paragraph", "heading" -> INLINE;
            case "codeBlock" -> Set.of("text");
            case "bulletList", "orderedList" -> Set.of("listItem");
            case "table" -> Set.of("tableRow");
            case "tableRow" -> Set.of("tableCell", "tableHeader");
            case "tableCell", "tableHeader" -> BLOCK;
            default -> Set.of();
        };
        if ("text".equals(type)) {
            var value = node.get("text");
            if (value == null || !value.isTextual() || value.textValue().isEmpty() || value.textValue().length() > maxText)
                throw LessonProblem.invalid(path + ".text", "Ожидается текст");
            String text = value.textValue();
            textLength += text.length();
            if (attrs != null || node.has("content")) throw LessonProblem.invalid(path, "Некорректный текстовый узел");
            marks(node.get("marks"), path + ".marks");
            return;
        }
        if (node.has("text") || node.has("marks")) throw LessonProblem.invalid(path, "Поля текста доступны только текстовому узлу");
        attributes(type, attrs, path + ".attrs");
        var content = node.get("content");
        if (content != null) {
            if (!content.isArray() || children.isEmpty()) throw LessonProblem.invalid(path + ".content", "Недопустимое содержимое узла");
            for (int index = 0; index < content.size(); index++) {
                node(content.get(index), path + ".content[" + index + "]", depth + 1, children);
            }
        }
        if (!Set.of("paragraph", "heading", "codeBlock").contains(type) && !children.isEmpty()
                && (content == null || content.isEmpty())) {
            throw LessonProblem.invalid(path + ".content", "Элемент должен содержать текст или вложенные элементы");
        }
        if ("table".equals(type) && content != null && content.size() > 200)
            throw LessonProblem.invalid(path, "В таблице не более 200 строк");
        if ("tableRow".equals(type) && content != null && content.size() > 20)
            throw LessonProblem.invalid(path, "В таблице не более 20 столбцов");
    }

    private void attributes(String type, JsonNode attrs, String path) {
        switch (type) {
            case "heading" -> {
                LessonDocuments.keys(attrs, path, "level");
                integer(attrs.get("level"), path + ".level", 2, 4);
            }
            case "callout" -> {
                LessonDocuments.keys(attrs, path, "style");
                if (!Set.of("note", "tip", "warning", "info", "important").contains(attrs.path("style").asText()))
                    throw LessonProblem.invalid(path + ".style", "Неизвестный вид акцента");
            }
            case "orderedList" -> {
                if (attrs == null) return;
                LessonDocuments.keys(attrs, path, "start", "type");
                if (attrs.has("start")) integer(attrs.get("start"), path + ".start", 1, 1000000);
                if (attrs.hasNonNull("type")) throw LessonProblem.invalid(path + ".type", "Поддерживается числовой список");
            }
            case "codeBlock" -> {
                if (attrs == null) return;
                LessonDocuments.keys(attrs, path, "language");
                optionalText(attrs, "language", path, 100);
            }
            case "tableCell", "tableHeader" -> {
                if (attrs == null) return;
                LessonDocuments.keys(attrs, path, "colspan", "rowspan", "colwidth", "align");
                for (String span : List.of("colspan", "rowspan")) if (attrs.has(span)) integer(attrs.get(span), path + "." + span, 1, 20);
                // Ширину и выравнивание пока не редактируем: arbitrary CSS не проходит в рендер.
                if (attrs.hasNonNull("colwidth") || attrs.hasNonNull("align"))
                    throw LessonProblem.invalid(path, "Произвольное оформление ячейки не поддерживается");
            }
            case "mediaImage", "mediaVideo" -> {
                LessonDocuments.keys(attrs, path, "assetId", "alt", "caption", "transcript", "posterAssetId", "captionsAssetId", "presentation");
                LessonDocuments.uuid(attrs.get("assetId"), path + ".assetId");
                if ("mediaImage".equals(type)) {
                    LessonDocuments.string(attrs.get("alt"), path + ".alt", 1000);
                    LessonDocuments.validateImagePresentation(attrs, path);
                } else if (attrs.hasNonNull("presentation")) {
                    throw LessonProblem.invalid(path + ".presentation", "Режим показа доступен для изображений");
                }
                optionalText(attrs, "alt", path, 1000);
                optionalText(attrs, "caption", path, 1000);
                optionalText(attrs, "transcript", path, maxText);
                textLength += attrs.path("transcript").asText("").length();
                for (String field : List.of("posterAssetId", "captionsAssetId"))
                    if (attrs.hasNonNull(field)) LessonDocuments.uuid(attrs.get(field), path + "." + field);
            }
            default -> { if (attrs != null) LessonDocuments.keys(attrs, path); }
        }
    }

    private static void integer(JsonNode value, String path, int min, int max) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max)
            throw LessonProblem.invalid(path, "Число вне допустимого диапазона");
    }

    private static void optionalText(JsonNode object, String name, String path, int limit) {
        var value = object.get(name);
        if (value != null && !value.isNull() && (!value.isTextual() || value.textValue().length() > limit))
            throw LessonProblem.invalid(path + "." + name, "Слишком длинная или некорректная строка");
    }

    private static void marks(JsonNode marks, String path) {
        if (marks == null) return;
        if (!marks.isArray() || marks.size() > 6) throw LessonProblem.invalid(path, "Некорректное форматирование");
        var used = new java.util.HashSet<String>();
        for (var mark : marks) {
            LessonDocuments.keys(mark, path, "type", "attrs");
            String type = LessonDocuments.string(mark.get("type"), path + ".type", 20);
            if (!used.add(type)) throw LessonProblem.invalid(path, "Повторное форматирование");
            if ("link".equals(type)) {
                var attrs = mark.get("attrs");
                LessonDocuments.keys(attrs, path + ".attrs", "href", "target", "rel", "class", "title");
                LessonDocuments.validateUrl(LessonDocuments.string(attrs.get("href"), path + ".attrs.href", 2048), path + ".attrs.href");
                for (String key : List.of("target", "rel", "class", "title")) optionalText(attrs, key, path + ".attrs", 240);
            } else {
                if (!Set.of("bold", "italic", "underline", "strike", "code").contains(type))
                    throw LessonProblem.invalid(path, "Неизвестное форматирование");
                if (mark.has("attrs")) LessonDocuments.keys(mark.get("attrs"), path + ".attrs");
            }
        }
    }

    /** Собирает медиа из всех вложенных узлов для проверки и привязки к релизу. */
    static void assets(JsonNode node, String path, List<LessonDocuments.AssetRef> refs) {
        String type = node.path("type").asText();
        if ("mediaImage".equals(type) || "mediaVideo".equals(type)) {
            var attrs = node.path("attrs");
            addAsset(attrs, "assetId", path, refs, "mediaImage".equals(type)
                    ? new String[]{"image/png", "image/jpeg", "image/webp"} : new String[]{"video/mp4", "video/webm"});
            addAsset(attrs, "posterAssetId", path, refs, "image/png", "image/jpeg", "image/webp");
            addAsset(attrs, "captionsAssetId", path, refs, "text/vtt");
        }
        for (int i = 0; i < node.path("content").size(); i++) assets(node.path("content").get(i), path + ".content[" + i + "]", refs);
    }

    private static void addAsset(JsonNode attrs, String field, String path, List<LessonDocuments.AssetRef> refs, String... types) {
        if (attrs.hasNonNull(field)) refs.add(new LessonDocuments.AssetRef(UUID.fromString(attrs.path(field).asText()), path + ".attrs." + field, types));
    }
}
