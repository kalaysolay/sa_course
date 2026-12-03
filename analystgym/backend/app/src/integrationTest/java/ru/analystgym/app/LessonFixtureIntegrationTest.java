package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.analystgym.identity.security.Roles;

/** Проверяет библиотеку фикстур на PostgreSQL через авторское HTTP API. */
@Testcontainers
class LessonFixtureIntegrationTest extends InteractiveLessonHttpTest {
    private static final String FIXTURES = "/api/admin/fixtures";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
    }

    /** Редакция и её копия сохраняют исходные данные после сохранения нового черновика. */
    @Test
    void pinsAndCopiesExactRestFixtureVersion() throws Exception {
        var editor = editor();
        int initialFixtures = get(editor, FIXTURES + "?kind=rest").size();
        var rest = Map.of("kind", "rest", "title", "Созданная заявка", "data", Map.of("applications", List.of(
                Map.of("id", 12, "client", "Анна", "product", "GYM", "status", "NEW"))));
        var student = login(account().email());
        expect(request("POST", FIXTURES, student, rest, java.util.UUID.randomUUID().toString(), true), 403);
        var fixture = create(editor, FIXTURES, rest);
        String path = FIXTURES + "/" + text(fixture, "id");
        var revision = create(editor, path + "/revisions", Map.of("expectedVersion", 0));
        String revisionId = text(revision, "id");
        var changed = put(editor, path + "/draft", Map.of("expectedVersion", 0, "title", "Пустая среда",
                "data", Map.of("applications", List.of())));
        assertThat(version(changed)).isOne();
        expect(request("PUT", path + "/draft", editor, Map.of("expectedVersion", 0, "title", "Конфликт",
                "data", Map.of("applications", List.of())), null, true), 409);

        var pinned = get(editor, FIXTURES + "/revisions/" + revisionId);
        assertThat(pinned.at("/data/applications/0/client").asText()).isEqualTo("Анна");
        var copy = create(editor, FIXTURES, Map.of("copy", true, "sourceRevisionId", revisionId));
        assertThat(text(copy, "id")).isNotEqualTo(text(fixture, "id"));
        assertThat(get(editor, FIXTURES + "/" + text(copy, "id") + "/draft").path("data")).isEqualTo(pinned.path("data"));
        assertThat(get(editor, FIXTURES + "?kind=rest").size()).isEqualTo(initialFixtures + 2);
        expect(request("GET", FIXTURES + "/revisions/" + revisionId, student, null, null, false), 403);
    }

    /** Хранит типизированные SQL-строки и отклоняет дубли первичного ключа. */
    @Test
    void checksSqlFixtureShapeBeforePinning() throws Exception {
        var editor = editor();
        var columns = List.of(Map.of("name", "id", "type", "integer", "nullable", false),
                Map.of("name", "amount", "type", "numeric", "nullable", false));
        var duplicate = Map.of("name", "applications", "columns", columns, "primaryKey", List.of("id"),
                "rows", List.of(List.of(1, "15.0"), List.of(1, "24.1")));
        expect(request("POST", FIXTURES, editor, Map.of("kind", "sql", "title", "Суммы",
                "data", Map.of("tables", List.of(duplicate))), java.util.UUID.randomUUID().toString(), true), 400);
        var valid = Map.of("name", "applications", "columns", columns, "primaryKey", List.of("id"),
                "rows", List.of(List.of(1, "15.0"), List.of(2, "-24.1")));
        var fixture = create(editor, FIXTURES, Map.of("kind", "sql", "title", "Суммы",
                "data", Map.of("tables", List.of(valid))));
        var revision = create(editor, FIXTURES + "/" + text(fixture, "id") + "/revisions", Map.of("expectedVersion", 0));
        assertThat(get(editor, FIXTURES + "/revisions/" + text(revision, "id")).at("/data/tables/0/rows/1/1").asText())
                .isEqualTo("-24.1");
    }

    private Session editor() throws Exception {
        var actor = account();
        setRole(actor, Roles.METHODIST);
        return login(actor.email());
    }
}
