package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.analystgym.identity.security.Roles;

/** Импорт Markdown проверяется по настоящему HTTP и изменениям черновика в PostgreSQL. */
@Testcontainers
@TestPropertySource(properties = "content.lessons.max-blocks=3")
class LessonImportIntegrationTest extends InteractiveLessonHttpTest {
    private static final String ANSWERS = "## Закрытый критерий автора\nСовпадение скрытого результата.";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired JdbcClient db;

    /** Блоки дописываются в черновик, закрытый текст видит автор, а закреплённый релиз остаётся прежним. */
    @Test
    void importedContentIsDraftOnlyAndAnswersNeverEnterARelease() throws Exception {
        var editor = account();
        setRole(editor, Roles.METHODIST);
        var author = login(editor.email());
        var student = login(account().email());
        var reviewerAccount = account();
        setRole(reviewerAccount, Roles.REVIEWER);
        var reviewer = login(reviewerAccount.email());
        var course = createCourse(author);
        String courseId = text(course, "id");
        String draft = ADMIN + "/" + courseId;
        var module = createModule(author, draft, version(course), "Программа", 0);
        var lesson = createLesson(author, draft, module.version(), module.id(), true, 0);
        String adminLesson = draft + "/lessons/" + lesson.id();
        String publicLesson = PUBLIC + "/" + courseId + "/preview-lessons/" + lesson.id();
        String importPath = adminLesson + "/import";
        String placement = id();
        var initial = put(author, adminLesson + "/document", Map.of("expectedVersion", lesson.version(),
                "document", document(lesson.id(), placement, "Первый блок")));
        String originalRelease = publish(author, draft, version(initial));
        var run = create(student, PUBLIC + "/" + courseId + "/enrollments", Map.of());
        String pinnedLesson = "/api/learning/runs/" + text(run, "id") + "/lessons/" + lesson.id();
        assertThat(text(run, "releaseId")).isEqualTo(originalRelease);

        String key = id();
        var input = Map.of("expectedVersion", version(initial), "lectureMarkdown", "## Новая лекция",
                "exercisesMarkdown", "- Выполните упражнение", "answersMarkdown", ANSWERS);
        expect(request("POST", importPath, author, input, key, false), 403);
        expect(request("POST", importPath, student, input, key, true), 403);
        expect(request("POST", importPath, reviewer, input, key, true), 403);
        expect(request("POST", importPath, author, Map.of("expectedVersion", version(initial), "sourcePath", "lecture.md"), id(), true), 400);
        var response = expect(request("POST", importPath, author, input, key, true), 200);
        var imported = body(response);
        assertThat(imported.size()).isOne();
        assertThat(version(imported)).isEqualTo(version(initial) + 1);
        assertThat(body(expect(request("POST", importPath, author, input, key, true), 200))).isEqualTo(imported);
        expect(request("POST", importPath, author, input, id(), true), 409);
        var blocks = get(author, adminLesson + "/document").at("/document/blocks");
        assertThat(blocks.size()).isEqualTo(3);
        assertThat(text(blocks.get(0), "id")).isEqualTo(placement);
        assertThat(blocks.at("/1/section").asText()).isEqualTo("lecture");
        assertThat(blocks.at("/1/content/source").asText()).isEqualTo(input.get("lectureMarkdown"));
        assertThat(blocks.at("/2/type").asText()).isEqualTo("text");
        assertThat(blocks.at("/2/section").asText()).isEqualTo("materials");
        assertThat(blocks.at("/2/content/source").asText()).isEqualTo(input.get("exercisesMarkdown"));
        assertThat(blocks.get(2).has("required")).isFalse();

        String answerPath = importPath + "/answers";
        var privateAnswer = expect(request("GET", answerPath, author, null, null, false), 200);
        assertThat(privateAnswer.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(text(body(privateAnswer), "markdown")).isEqualTo(ANSWERS);
        expect(request("GET", answerPath, student, null, null, false), 403);
        expect(request("GET", answerPath, reviewer, null, null, false), 403);
        assertThat(get(null, publicLesson).at("/document/blocks").size()).isOne();
        assertThat(get(student, pinnedLesson).at("/document/blocks").size()).isOne();

        var invalid = Map.of("expectedVersion", version(imported), "lectureMarkdown", "Блок сверх лимита", "answersMarkdown", "Этот ответ должен откатиться");
        expect(request("POST", importPath, author, invalid, id(), true), 400);
        assertThat(text(get(author, answerPath), "markdown")).isEqualTo(ANSWERS);
        assertThat(version(get(author, adminLesson + "/document"))).isEqualTo(version(imported));

        var preview = create(author, "/api/admin/previews", Map.of(
                "courseId", courseId, "lessonId", lesson.id(), "expectedVersion", version(imported)));
        assertNoAnswers(get(reviewer, "/api/admin/previews/" + text(preview, "id")));
        String nextRelease = publish(author, draft, version(imported));
        assertThat(nextRelease).isNotEqualTo(originalRelease);
        var published = get(null, publicLesson);
        assertThat(published.at("/document/blocks").size()).isEqualTo(3);
        assertNoAnswers(published);
        assertNoAnswers(get(author, draft + "/releases"));
        assertThat(get(student, pinnedLesson).at("/document/blocks").size()).isOne();
        assertThat(db.sql("SELECT count(*) FROM audit_log WHERE action='lesson.import' AND target=?")
                .param(lesson.id()).query(Long.class).single()).isOne();
    }

    private String publish(Session author, String course, int version) throws Exception {
        var check = preflight(author, course, version);
        assertThat(text(check, "status")).isEqualTo("passed");
        return text(create(author, course + "/releases",
                Map.of("expectedDraftVersion", version, "preflightId", text(check, "id"))), "id");
    }

    private static void assertNoAnswers(JsonNode view) { assertThat(view.toString()).doesNotContain("Закрытый критерий автора"); }

    private static String id() { return UUID.randomUUID().toString(); }
}
