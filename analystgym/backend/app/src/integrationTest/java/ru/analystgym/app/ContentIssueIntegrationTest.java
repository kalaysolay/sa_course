package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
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

/** Сообщение об ошибке, согласие, разграничение прав и квота через HTTP и PostgreSQL. */
@Testcontainers
@TestPropertySource(properties = "content.issues.per-user-per-day=3")
class ContentIssueIntegrationTest extends InteractiveLessonHttpTest {
    private static final String ISSUES = "/api/admin/content-issues";
    private static final String HIDDEN_EXPLANATION = "Закрытое объяснение";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired JdbcClient db;

    /** Контекст нельзя присвоить, ответ прикладывается с согласием, закрытие и дневная квота атомарны. */
    @Test
    void reportIsPrivateUntilExplicitAttachmentAndResolutionIsVersioned() throws Exception {
        var editor = account();
        setRole(editor, Roles.METHODIST);
        var author = login(editor.email());
        var source = publish(author);
        var reporter = login(account().email());
        var outsiderAccount = account();
        setRole(outsiderAccount, Roles.REVIEWER);
        var outsider = login(outsiderAccount.email());
        String block = blockFor(reporter, source);
        String otherBlock = blockFor(outsider, source);
        String path = block + "/issues";
        var answer = Map.of("answers", List.of(Map.of("questionId", source.question(), "optionIds", List.of(source.chosen()))));
        put(reporter, block + "/draft", Map.of("expectedVersion", 0, "payload", answer));
        String check = text(body(expect(request("POST", block + "/checks", reporter, answer, id(), true), 202)), "id");
        String otherCheck = text(body(expect(request("POST", otherBlock + "/checks", outsider, answer, id(), true), 202)), "id");

        String key = id();
        var message = Map.of("message", "Формулировка допускает два толкования", "checkId", check);
        expect(request("POST", path, reporter, message, key, false), 403);
        expect(request("POST", path, outsider, message, key, true), 404);
        expect(request("POST", path, reporter, Map.of("message", "Схема", "credentials", Map.of()), id(), true), 400);
        expect(request("POST", path, reporter, Map.of("message", "Чужой результат", "checkId", otherCheck), id(), true), 404);
        var report = body(expect(request("POST", path, reporter, message, key, true), 201));
        String reportId = text(report, "id");
        assertThat(text(body(expect(request("POST", path, reporter, message, key, true), 201)), "id")).isEqualTo(reportId);
        expect(request("POST", path, reporter, Map.of("message", "Другие данные"), key, true), 409);
        String sharedId = text(create(reporter, path, Map.of("message", "Приложен выбранный ответ", "shareSolution", true)), "id");
        expect(request("GET", ISSUES, reporter, null, null, false), 403);
        expect(request("GET", ISSUES, outsider, null, null, false), 403);
        var items = get(author, ISSUES);
        assertThat(items.size()).isEqualTo(2);
        var unshared = byId(items, reportId);
        assertThat(text(unshared, "checkId")).isEqualTo(check);
        assertThat(unshared.path("attachedSolution").isNull()).isTrue();
        var shared = byId(items, sharedId);
        assertThat(shared.at("/attachedSolution/0/choices/0").asText()).isEqualTo("Выбор ученика");
        assertThat(items.toString()).doesNotContain(HIDDEN_EXPLANATION, "Эталон", "reporterId", "ownerId");
        assertThat(text(shared, "lessonId")).isEqualTo(source.lesson());
        assertThat(text(shared, "releaseId")).isEqualTo(source.release());

        var resolution = Map.of("status", "resolved", "expectedVersion", 0, "resolution", "Уточним вопрос в следующей редакции");
        expect(request("PUT", ISSUES + "/" + sharedId, author, resolution, null, false), 403);
        assertThat(text(put(author, ISSUES + "/" + sharedId, resolution), "status")).isEqualTo("resolved");
        expect(request("PUT", ISSUES + "/" + sharedId, author, resolution, null, true), 409);
        assertThat(text(byId(get(author, ISSUES + "?status=resolved"), sharedId), "resolution")).isEqualTo(resolution.get("resolution"));
        assertThat(db.sql("SELECT count(*) FROM audit_log WHERE action='lesson.issue.resolve' AND target=?")
                .param(sharedId).query(Long.class).single()).isOne();
        setRole(editor, Roles.REVIEWER);
        expect(request("GET", ISSUES, author, null, null, false), 403);

        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = threads.submit(() -> request("POST", path, reporter, Map.of("message", "Одна запись"), id(), true).statusCode());
            var second = threads.submit(() -> request("POST", path, reporter, Map.of("message", "Другая запись"), id(), true).statusCode());
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(201, 429);
        }
        assertThat(text(body(expect(request("POST", path, reporter, message, key, true), 201)), "id")).isEqualTo(reportId);
    }

    private String blockFor(Session user, Published source) throws Exception {
        var run = create(user, PUBLIC + "/" + source.course() + "/enrollments", Map.of());
        return "/api/learning/runs/" + text(run, "id") + "/blocks/" + source.placement();
    }

    private Published publish(Session author) throws Exception {
        var course = createCourse(author);
        String courseId = text(course, "id");
        String path = ADMIN + "/" + courseId;
        var module = createModule(author, path, version(course), "Тест по теме", 0);
        var lesson = createLesson(author, path, module.version(), module.id(), true, 0);
        String question = id(), correct = id(), chosen = id(), placement = id();
        String activities = "/api/admin/activities";
        var draft = create(author, activities, Map.of("kind", "quiz", "authorConfig", Map.of(
                "title", "Тест", "instructions", "Выберите ответ", "passingPercent", 100,
                "questions", List.of(Map.of("id", question, "type", "single", "prompt", "Какой вариант подходит?",
                        "options", List.of(Map.of("id", correct, "text", "Эталон"), Map.of("id", chosen, "text", "Выбор ученика")),
                        "correctOptionIds", List.of(correct), "explanation", HIDDEN_EXPLANATION)))));
        var activity = create(author, activities + "/" + text(draft, "id") + "/revisions", Map.of("expectedVersion", version(draft)));
        var doc = document(lesson.id(), id(), "Текст урока");
        ((ArrayNode) doc.path("blocks")).addObject().put("id", placement).put("type", "quiz")
                .put("section", "lecture").put("required", true).put("activityRevisionId", text(activity, "id"));
        var saved = put(author, path + "/lessons/" + lesson.id() + "/document", Map.of("expectedVersion", lesson.version(), "document", doc));
        var verified = preflight(author, path, version(saved));
        assertThat(text(verified, "status")).isEqualTo("passed");
        var release = create(author, path + "/releases", Map.of("expectedDraftVersion", version(saved), "preflightId", text(verified, "id")));
        return new Published(courseId, lesson.id(), placement, text(release, "id"), question, chosen);
    }

    private static JsonNode byId(JsonNode items, String id) {
        for (var item : items) if (id.equals(text(item, "id"))) return item;
        throw new AssertionError("Обращение «" + id + "» не найдено");
    }

    private static String id() { return UUID.randomUUID().toString(); }

    private record Published(String course, String lesson, String placement, String release, String question, String chosen) { }
}
