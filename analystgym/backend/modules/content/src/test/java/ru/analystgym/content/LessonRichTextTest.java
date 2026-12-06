package ru.analystgym.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Проверяет контракт визуального текста, совместимость старых уроков и вложенные файлы. */
class LessonRichTextTest {
    private final ObjectMapper json = new ObjectMapper();
    private final LessonDocuments documents = new LessonDocuments(100, 50000, null, null, null);
    private final UUID lesson = UUID.fromString("20000000-0000-4000-8000-000000000001");

    /** Форматирование, пробелы между выделениями и пустые абзацы переживают сохранение. */
    @Test
    void preservesRichDocumentAndWhitespace() throws Exception {
        var body = document("""
            {"type":"doc","content":[
              {"type":"heading","attrs":{"level":2},"content":[{"type":"text","text":"Запрос"}]},
              {"type":"paragraph","content":[{"type":"text","text":"GET","marks":[{"type":"bold"}]},
                {"type":"text","text":" "},{"type":"text","text":"данные","marks":[{"type":"italic"}]}]},
              {"type":"paragraph"}
            ]}
            """);
        var parsed = documents.parse(lesson, body);
        assertThat(parsed.blocks().getFirst().content().path("doc")).isEqualTo(body.path("blocks").get(0).path("content").path("doc"));
        assertThat(documents.publicView(parsed).blocks().getFirst().content()).isEqualTo(parsed.blocks().getFirst().content());
    }

    /** Медиа внутри акцента участвует в тех же проверках прав и готовности релиза, что старый image-блок. */
    @Test
    void collectsAllNestedAssetReferences() throws Exception {
        var body = document("""
            {"type":"doc","content":[{"type":"callout","attrs":{"style":"tip"},"content":[
              {"type":"mediaImage","attrs":{"assetId":"40000000-0000-4000-8000-000000000001","alt":"Схема"}},
              {"type":"mediaVideo","attrs":{"assetId":"40000000-0000-4000-8000-000000000002",
                "posterAssetId":"40000000-0000-4000-8000-000000000003","captionsAssetId":"40000000-0000-4000-8000-000000000004"}}
            ]}]}
            """);
        var refs = documents.assets(documents.parse(lesson, body));
        assertThat(refs).hasSize(4);
        assertThat(refs.get(0).types()).containsExactly("image/png", "image/jpeg", "image/webp");
        assertThat(refs.get(1).types()).containsExactly("video/mp4", "video/webm");
        assertThat(refs.get(3).types()).containsExactly("text/vtt");
        assertThat(refs.get(0).path()).contains(".content.doc.content[0].content[0].attrs.assetId");
    }

    /** Неизвестные узлы, обработчики событий, внешние медиа и javascript-ссылки отклоняются сервером. */
    @Test
    void rejectsExecutableOrUnrecognisedContent() throws Exception {
        for (String node : new String[]{
            "{\"type\":\"html\",\"text\":\"<script>alert(1)</script>\"}",
            "{\"type\":\"paragraph\",\"attrs\":{\"onclick\":\"alert(1)\"}}",
            "{\"type\":\"mediaImage\",\"attrs\":{\"assetId\":\"https://external.test/image.png\",\"alt\":\"Схема\"}}",
            "{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"ссылка\",\"marks\":[{\"type\":\"link\",\"attrs\":{\"href\":\"javascript:alert(1)\"}}]}]}"
        }) {
            var body = document("{\"type\":\"doc\",\"content\":[" + node + "]}");
            assertThatThrownBy(() -> documents.parse(lesson, body)).isInstanceOf(LessonProblem.class);
        }
    }

    /** Структура таблицы соответствует JSON редактора, а бесконечная вложенность ограничена. */
    @Test
    void acceptsTablesAndLimitsDepth() throws Exception {
        var table = document("""
            {"type":"doc","content":[{"type":"table","content":[{"type":"tableRow","content":[
              {"type":"tableHeader","attrs":{"colspan":1,"rowspan":1,"colwidth":null,"align":null},"content":[{"type":"paragraph"}]}
            ]}]}]}
            """);
        assertThat(documents.parse(lesson, table).blocks()).hasSize(1);
        String nested = "{\"type\":\"paragraph\"}";
        for (int i = 0; i < 30; i++) nested = "{\"type\":\"blockquote\",\"content\":[" + nested + "]}";
        var body = document("{\"type\":\"doc\",\"content\":[" + nested + "]}");
        assertThatThrownBy(() -> documents.parse(lesson, body)).isInstanceOf(LessonProblem.class);
    }

    /** Существующие Markdown-документы продолжают читаться и сохраняться без миграции БД. */
    @Test
    void keepsExistingMarkdownContract() throws Exception {
        var body = document("{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\"}]}");
        ((ObjectNode) body.path("blocks").get(0)).set("content", json.readTree("{\"format\":\"markdown\",\"source\":\"## Старый урок\"}"));
        assertThat(documents.parse(lesson, body).blocks().getFirst().content().path("source").asText()).isEqualTo("## Старый урок");
    }

    private ObjectNode document(String doc) throws Exception {
        var body = json.createObjectNode().put("schemaVersion", 1).put("lessonId", lesson.toString());
        var block = body.putArray("blocks").addObject().put("id", "30000000-0000-4000-8000-000000000001").put("type", "text").put("section", "lecture");
        block.putObject("content").put("format", "richtext").set("doc", json.readTree(doc));
        return body;
    }
}
