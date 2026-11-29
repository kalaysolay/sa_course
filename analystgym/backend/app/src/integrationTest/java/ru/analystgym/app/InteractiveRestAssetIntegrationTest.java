package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.analystgym.content.AssetCleanup;
import ru.analystgym.identity.security.Roles;
import ru.analystgym.labs.LabCoordinator;

/** Проверяет привязку файла к опубликованной версии через реальную очередь и учебный HTTP. */
@Testcontainers
@TestPropertySource(properties = {"labs.enabled=true", "labs.rest-enabled=true", "labs.control.local-enabled=true",
        "labs.protection.watchdog-heartbeat-ms=1000"})
class InteractiveRestAssetIntegrationTest extends InteractiveLessonHttpTest {
    private static final String CONTROL_SECRET = UUID.randomUUID().toString();
    private static final byte[] FILE = "Файл учебного запроса\nПроверка передачи".getBytes(StandardCharsets.UTF_8);

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
        properties.add("labs.control.secret", () -> CONTROL_SECRET);
    }

    @Autowired JdbcClient db;
    @Autowired LabCoordinator labs;
    @Autowired AssetCleanup cleanup;
    @TempDir Path logs;

    /** Закреплённый starter доступен как учебное тело. Закрытый файл эталона и посторонний файл не читаются. */
    @Test
    void publishesAndUsesBoundReadyFilesWithoutExposingBytes() throws Exception {
        var editor = account();
        setRole(editor, Roles.METHODIST);
        var author = login(editor.email());
        String starterFile = file(author, FILE);
        String privateFile = file(author, "Файл закрытого эталона".getBytes(StandardCharsets.UTF_8));
        String otherFile = file(author, "Посторонняя загрузка".getBytes(StandardCharsets.UTF_8));
        var course = createCourse(author);
        String courseId = text(course, "id");
        String coursePath = ADMIN + "/" + courseId;
        var module = createModule(author, coursePath, version(course), "Вложения", 0);
        var lesson = createLesson(author, coursePath, module.version(), module.id(), true, 0);
        var fixture = create(author, "/api/admin/fixtures", Map.of("kind", "rest", "title", "Одна заявка",
                "data", Map.of("applications", List.of(Map.of("id", 7, "client", "Аналитик", "product", "GYM", "status", "NEW")))));
        var seed = create(author, "/api/admin/fixtures/" + text(fixture, "id") + "/revisions",
                Map.of("expectedVersion", version(fixture)));
        ObjectNode definition = definition(text(seed, "id"), starterFile, privateFile);
        var altered = definition.deepCopy();
        ((ObjectNode) altered.at("/starter/body")).put("bytesBase64", "ZGVtbw==");
        expect(request("POST", "/api/admin/activities", author, Map.of("kind", "rest", "authorConfig", altered),
                UUID.randomUUID().toString(), true), 400);

        var activity = create(author, "/api/admin/activities", Map.of("kind", "rest", "authorConfig", definition));
        var revision = create(author, "/api/admin/activities/" + text(activity, "id") + "/revisions",
                Map.of("expectedVersion", version(activity)));
        db.sql("""
                UPDATE lesson_assets SET created_at=now()-interval '2 days' WHERE id IN (?,?)
                """).params(UUID.fromString(starterFile), UUID.fromString(privateFile)).update();
        assertThat(cleanup.removeExpired()).isZero();

        String placement = UUID.randomUUID().toString();
        var draft = document(lesson.id(), UUID.randomUUID().toString(), "Переносим файл");
        ((ArrayNode) draft.path("blocks")).addObject().put("id", placement).put("type", "lab.rest")
                .put("section", "practice").put("required", true).put("activityRevisionId", text(revision, "id"));
        var saved = put(author, coursePath + "/lessons/" + lesson.id() + "/document",
                Map.of("expectedVersion", lesson.version(), "document", draft));
        int current = version(saved);
        var preview = create(author, "/api/admin/previews",
                Map.of("expectedVersion", current, "courseId", courseId, "lessonId", lesson.id()));

        Path log = logs.resolve("asset-supervisor.log");
        var runtime = supervisor(log);
        try {
            await(runtime, log, () -> db.sql("SELECT online FROM lab_resources WHERE kind='rest'")
                    .query(Boolean.class).single());
            var preflight = postAccepted(author, "/api/admin/previews/" + text(preview, "id")
                    + "/blocks/" + placement + "/rest-preflight", Map.of());
            var proof = complete(author, editor.id(), preflight, runtime, log);
            assertThat(proof.at("/result/outcome").asText()).isEqualTo("passed");
            assertThat(proof.toString()).doesNotContain("bytesBase64", privateFile, "journal");
            var checked = preflight(author, coursePath, current);
            assertThat(text(checked, "status")).isEqualTo("passed");
            create(author, coursePath + "/releases",
                    Map.of("expectedDraftVersion", current, "preflightId", text(checked, "id")));
            var publicLesson = get(null, PUBLIC + "/" + courseId + "/preview-lessons/" + lesson.id());
            assertThat(publicLesson.at("/document/blocks/1/rest/starter/body/assetId").asText()).isEqualTo(starterFile);
            assertThat(publicLesson.toString()).doesNotContain(privateFile, "referenceActions", "bytesBase64");

            var learner = account();
            var student = login(learner.email());
            String run = text(create(student, PUBLIC + "/" + courseId + "/enrollments", Map.of()), "id");
            var started = postAccepted(student, "/api/learning/runs/" + run + "/blocks/" + placement + "/lab-sessions", Map.of());
            UUID session = UUID.fromString(text(started, "id"));
            await(runtime, log, () -> "ready".equals(labs.get(learner.id(), session).status()));
            String operations = "/api/labs/sessions/" + session + "/operations";
            expect(request("GET", "/api/assets/" + starterFile + "/content", student, null, null, false), 404);
            for (String denied : List.of(privateFile, otherFile)) {
                expect(request("POST", operations, student, operation("upload", "POST", "/applications/7/attachments",
                        Map.of("mode", "multipart", "title", "Вложение", "assetId", denied)),
                        UUID.randomUUID().toString(), true), 404);
            }
            var upload = complete(student, learner.id(), postAccepted(student, operations, operation("upload", "POST",
                    "/applications/7/attachments", Map.of("mode", "multipart", "title", "Вложение", "assetId", starterFile))),
                    runtime, log);
            assertThat(upload.at("/result/httpStatus").asInt()).isEqualTo(201);
            assertThat(json.readTree(upload.at("/result/body/text").asText()).path("sizeBytes").asInt()).isEqualTo(FILE.length);

            var download = complete(student, learner.id(), postAccepted(student, operations, operation("download", "GET",
                    "/attachments/1", Map.of("mode", "none"))), runtime, log);
            var echo = complete(student, learner.id(), postAccepted(student, operations, operation("echo", "POST",
                    "/echo", Map.of("mode", "binary", "assetId", starterFile))), runtime, log);
            for (var result : List.of(download, echo)) {
                assertThat(result.at("/result/httpStatus").asInt()).isEqualTo(200);
                assertThat(result.at("/result/body/sizeBytes").asInt()).isEqualTo(FILE.length);
                assertThat(result.toString()).doesNotContain("bytesBase64", "download", Base64.getEncoder().encodeToString(FILE));
            }
            var close = postAccepted(student, "/api/labs/sessions/" + session + "/close", Map.of("expectedEpoch", 1));
            await(runtime, log, () -> labs.getOperation(learner.id(), UUID.fromString(text(close, "operationId"))).stopConfirmed());
        } finally {
            var children = runtime.descendants().toList();
            runtime.destroy();
            if (!runtime.waitFor(4, TimeUnit.SECONDS)) runtime.destroyForcibly();
            for (var child : children) if (child.isAlive()) child.destroyForcibly();
        }
    }

    private ObjectNode definition(String fixture, String starterFile, String privateFile) {
        var config = json.createObjectNode().put("kind", "rest").put("title", "Загрузка вложения")
                .put("instructions", "Отправьте и проверьте файл").put("trainingAuth", "none").put("fixtureRevisionId", fixture);
        config.putObject("template").put("id", "applications").put("version", 1);
        var starter = Map.of("mode", "multipart", "title", "Вложение", "assetId", starterFile);
        config.set("starter", starter("POST", "/applications/7/attachments", starter));
        config.putArray("editable").add("method").add("path").add("body");
        config.putArray("hints");
        var steps = config.putArray("steps");
        var actions = config.putArray("referenceActions");
        var rules = config.putObject("checks").put("kind", "rest_state").putArray("rules");
        for (String step : List.of("upload", "download", "echo")) {
            steps.addObject().put("id", step).put("instruction", "Выполните действие с файлом");
            rules.addObject().put("type", "response_status").put("stepId", step).put("status", step.equals("upload") ? 201 : 200);
        }
        actions.addObject().put("stepId", "upload").put("requestSource", "starter").put("authSource", "none");
        actions.addObject().put("stepId", "download").put("authSource", "none")
                .set("request", starter("GET", "/attachments/1", Map.of("mode", "none")));
        actions.addObject().put("stepId", "echo").put("authSource", "none")
                .set("request", starter("POST", "/echo", Map.of("mode", "binary", "assetId", privateFile)));
        return config;
    }

    private JsonNode starter(String method, String path, Map<String, String> body) {
        return json.valueToTree(Map.of("method", method, "pathTemplate", path, "pathParameters", List.of(),
                "query", List.of(), "headers", List.of(), "body", body));
    }

    private Map<String, Object> operation(String step, String method, String path, Map<String, String> body) {
        return Map.of("stepId", step, "expectedEpoch", 1, "command", Map.of("kind", "rest", "method", method, "path", path,
                "query", List.of(), "headers", List.of(), "auth", Map.of("mode", "none"), "body", body));
    }

    private String file(Session author, byte[] content) throws Exception {
        return text(upload(author, "request.txt", "text/plain", content), "id");
    }

    private JsonNode postAccepted(Session session, String path, Object payload) throws Exception {
        return body(expect(request("POST", path, session, payload, UUID.randomUUID().toString(), true), 202));
    }

    private JsonNode complete(Session session, UUID owner, JsonNode ticket, Process runtime, Path log) throws Exception {
        UUID id = UUID.fromString(text(ticket, "operationId"));
        await(runtime, log, () -> !List.of("queued", "running").contains(labs.getOperation(owner, id).status()));
        return get(session, text(ticket, "statusUrl"));
    }

    private Process supervisor(Path log) throws Exception {
        var java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        var process = new ProcessBuilder(java, "-cp", System.getProperty("analystgym.test.runtime.lib") + "/*",
                "ru.analystgym.labs.runtime.ApplicationsSupervisor");
        process.environment().put("LABS_CONTROL_PORT", Integer.toString(port));
        process.environment().put("LABS_CONTROL_SECRET", CONTROL_SECRET);
        process.environment().put("LAB_REST_RESOURCE_EPOCH", "1");
        return process.redirectErrorStream(true).redirectOutput(log.toFile()).start();
    }

    private static void await(Process process, Path log, BooleanSupplier ready) throws Exception {
        for (int attempt = 0; attempt < 100; attempt++) {
            if (ready.getAsBoolean()) return;
            if (!process.isAlive()) break;
            Thread.sleep(100);
        }
        throw new AssertionError("Локальный supervisor не подтвердил результат. " + Files.readString(log));
    }
}
