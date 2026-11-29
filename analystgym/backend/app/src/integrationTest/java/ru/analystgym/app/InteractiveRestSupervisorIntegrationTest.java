package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.analystgym.labs.LabSettings.Kind.REST;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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
import ru.analystgym.courses.LearningProgressProjector;
import ru.analystgym.identity.security.Roles;
import ru.analystgym.labs.LabCoordinator;

/** Проверяет локальный REST-контур через реальные процессы, HTTP и очередь PostgreSQL. */
@Testcontainers
@TestPropertySource(properties = {"labs.enabled=true", "labs.rest-enabled=true", "labs.control.local-enabled=true",
        "labs.protection.watchdog-heartbeat-ms=1000", "content.lessons.completion-initial-delay-ms=3600000"})
class InteractiveRestSupervisorIntegrationTest extends InteractiveLessonHttpTest {
    private static final String CONTROL_SECRET = UUID.randomUUID().toString();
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
    @Autowired LearningProgressProjector projector;
    @TempDir Path logs;

    /** Шлюз получает учебный 401, создаёт заявку, затем пересоздаёт только среду с той же фикстурой. */
    @Test
    void executesSignedHttpAndReprovisionsOnReset() throws Exception {
        UUID owner = account().id();
        var context = context(owner);
        var fixture = json.createObjectNode().put("trainingAuth", "bearer");
        fixture.putObject("fixture").putArray("applications").addObject()
                .put("id", 7).put("client", "Анна").put("status", "NEW").put("product", "GYM");
        Path log = logs.resolve("supervisor.log");
        var runtime = startSupervisor(log);
        UUID liveSession = null;
        try {
            awaitHeartbeat(runtime, log);
            var session = labs.start(context, fixture);
            liveSession = session.id();
            await("создание среды", runtime, log, () -> labs.get(owner, session.id()).status().equals("ready"));

            var anonymous = execute(owner, session.id(), 1, read("none"), false, runtime, log);
            assertThat(anonymous.result().get("httpStatus").asInt()).isEqualTo(401);
            var initial = execute(owner, session.id(), 1, read("session.read"), false, runtime, log);
            assertThat(json.readTree(initial.result().at("/body/text").asText()).path("total").asInt()).isEqualTo(1);

            var create = json.createObjectNode().put("method", "POST").put("path", "/applications").put("authSource", "session.write");
            create.putArray("query");
            create.putArray("headers").addObject().put("name", "Idempotency-Key").put("value", "first").put("enabled", true);
            create.putObject("body").put("mode", "raw").put("mediaType", "application/json")
                    .put("text", "{\"client\":\"Максим\",\"product\":\"GYM\"}");
            var posted = execute(owner, session.id(), 1, create, true, runtime, log);
            assertThat(posted.result().path("httpStatus").asInt()).isEqualTo(201);
            assertThat(json.readTree(posted.result().at("/body/text").asText()).path("id").asInt()).isEqualTo(8);

            labs.reset(owner, session.id(), 1);
            await("reset среды", runtime, log, () -> {
                var current = labs.get(owner, session.id());
                return current.epoch() == 2 && current.status().equals("ready");
            });
            var reset = execute(owner, session.id(), 2, read("session.read"), false, runtime, log);
            assertThat(json.readTree(reset.result().at("/body/text").asText()).path("total").asInt()).isEqualTo(1);
            var closing = labs.close(owner, session.id());
            await("подтверждённое закрытие", runtime, log,
                    () -> labs.getOperation(owner, closing.operationId()).stopConfirmed());
            assertThat(labs.get(owner, session.id()).status()).isEqualTo("closed");
            liveSession = null;
        } finally {
            if (liveSession != null && runtime.isAlive()) {
                try {
                    var closing = labs.close(owner, liveSession);
                    for (int i = 0; i < 15 && !labs.getOperation(owner, closing.operationId()).stopConfirmed(); i++) {
                        Thread.sleep(100);
                    }
                } catch (RuntimeException ignored) {
                    // Уничтожаем только процессы, созданные именно этим тестом.
                }
            }
            stopSupervisor(runtime);
        }
    }

    /** Эталон должен пройти реальный HTTP, прежде чем редакция сможет дать ученику зачёт. */
    @Test
    void publishesVerifiedRestAndProjectsLearnerCheckViaHttp() throws Exception {
        var editor = account();
        setRole(editor, Roles.METHODIST);
        var author = login(editor.email());
        var course = createCourse(author);
        String courseId = text(course, "id");
        String coursePath = ADMIN + "/" + courseId;
        var module = createModule(author, coursePath, version(course), "Повтор запроса", 0);
        var lesson = createLesson(author, coursePath, module.version(), module.id(), true, 0);
        var fixture = create(author, "/api/admin/fixtures",
                Map.of("kind", "rest", "title", "Пустой реестр", "data", Map.of("applications", List.of())));
        String fixturePath = "/api/admin/fixtures/" + text(fixture, "id") + "/revisions";
        var seed = create(author, fixturePath, Map.of("expectedVersion", version(fixture)));
        var raw = Map.of("mode", "raw", "mediaType", "application/json",
                "text", "{\"client\":\"Ученик\",\"product\":\"GYM\"}");
        var headers = List.of(Map.of("name", "Idempotency-Key", "value", "training-order", "enabled", true));
        var starter = Map.of("method", "POST", "pathTemplate", "/applications", "pathParameters", List.of(),
                "query", List.of(), "headers", headers, "body", raw);
        var config = json.createObjectNode().put("kind", "rest").put("title", "Идемпотентная заявка")
                .put("instructions", "Выполните POST дважды с одним ключом").put("trainingAuth", "bearer")
                .put("fixtureRevisionId", text(seed, "id"));
        config.putObject("template").put("id", "applications").put("version", 1);
        config.set("starter", json.valueToTree(starter));
        config.putArray("editable").add("auth");
        config.putArray("hints");
        var steps = config.putArray("steps");
        var actions = config.putArray("referenceActions");
        for (String step : List.of("create", "repeat")) {
            steps.addObject().put("id", step).put("instruction", "Отправьте заявку");
            actions.addObject().put("stepId", step).put("requestSource", "starter").put("authSource", "session.write");
        }
        var rules = config.putObject("checks").put("kind", "rest_state").putArray("rules");
        rules.addObject().put("type", "response_status").put("stepId", "create").put("status", 201);
        rules.addObject().put("type", "response_header").put("stepId", "create")
                .put("name", "Location").put("operator", "equals").put("value", "/applications/1");
        rules.addObject().put("type", "response_json").put("stepId", "create")
                .put("responsePointer", "/id").put("operator", "equals").put("value", 1);
        var equal = rules.addObject().put("type", "response_field_equal");
        equal.putObject("left").put("stepId", "create").put("responsePointer", "/id");
        equal.putObject("right").put("stepId", "repeat").put("responsePointer", "/id");
        rules.addObject().put("type", "same_idempotency_pair");
        rules.addObject().put("type", "created_resources").put("count", 1);

        String activities = "/api/admin/activities";
        var activity = create(author, activities, Map.of("kind", "rest", "authorConfig", config));
        var revision = create(author, activities + "/" + text(activity, "id") + "/revisions",
                Map.of("expectedVersion", version(activity)));
        String placement = UUID.randomUUID().toString();
        var draft = document(lesson.id(), UUID.randomUUID().toString(), "Повторяем запрос");
        ((ArrayNode) draft.path("blocks")).addObject().put("id", placement).put("type", "lab.rest")
                .put("section", "practice").put("required", true).put("activityRevisionId", text(revision, "id"));
        var saved = put(author, coursePath + "/lessons/" + lesson.id() + "/document",
                Map.of("expectedVersion", lesson.version(), "document", draft));
        int current = version(saved);
        assertThat(text(preflight(author, coursePath, current), "status")).isEqualTo("failed");
        var preview = create(author, "/api/admin/previews",
                Map.of("expectedVersion", current, "courseId", courseId, "lessonId", lesson.id()));

        Path log = logs.resolve("rest-publishing.log");
        var runtime = startSupervisor(log);
        try {
            awaitHeartbeat(runtime, log);
            var rehearsal = accepted(author, "/api/admin/previews/" + text(preview, "id") +
                    "/blocks/" + placement + "/rest-preflight", Map.of());
            var proof = operation(author, editor.id(), rehearsal, "operationId", runtime, log);
            assertThat(proof.at("/result/outcome").asText()).as("Эталон: %s", proof).isEqualTo("passed");
            assertThat(proof.toString()).doesNotContain("session.write", "journal", "training-order");
            var checked = preflight(author, coursePath, current);
            assertThat(text(checked, "status")).as("Снимок: %s", checked).isEqualTo("passed");
            create(author, coursePath + "/releases",
                    Map.of("expectedDraftVersion", current, "preflightId", text(checked, "id")));
            var publicLesson = get(null, PUBLIC + "/" + courseId + "/preview-lessons/" + lesson.id());
            assertThat(publicLesson.at("/document/blocks/1/rest/title").asText()).isEqualTo("Идемпотентная заявка");
            assertThat(publicLesson.toString()).doesNotContain("fixtureRevisionId", "referenceActions", "created_resources");

            var learner = account();
            var student = login(learner.email());
            var outsider = login(account().email());
            String run = text(create(student, PUBLIC + "/" + courseId + "/enrollments", Map.of()), "id");
            String runPath = "/api/learning/runs/" + run;
            String block = runPath + "/blocks/" + placement;
            String progress = runPath + "/lessons/" + lesson.id();
            put(student, progress + "/read", Map.of("readAcknowledged", true));
            var started = accepted(student, block + "/lab-sessions", Map.of());
            String session = text(started, "id");
            await("готовность ученической среды", runtime, log,
                    () -> "ready".equals(labs.get(learner.id(), UUID.fromString(session)).status()));
            String sessionPath = "/api/labs/sessions/" + session;
            expect(request("GET", sessionPath + "/credentials", outsider, null, null, false), 404);
            var credentials = get(student, sessionPath + "/credentials");
            assertThat(text(credentials, "mode")).isEqualTo("bearer");
            var command = Map.of("kind", "rest", "method", "POST", "path", "/applications",
                    "query", List.of(), "headers", headers, "body", raw,
                    "auth", Map.of("mode", "bearer", "credentialRef", text(credentials, "writeRef")));
            var first = accepted(student, sessionPath + "/operations",
                    Map.of("expectedEpoch", 1, "stepId", "create", "command", command));
            var firstResult = operation(student, learner.id(), first, "operationId", runtime, log);
            var second = accepted(student, sessionPath + "/operations",
                    Map.of("expectedEpoch", 1, "stepId", "repeat", "command", command));
            var secondResult = operation(student, learner.id(), second, "operationId", runtime, log);
            assertThat(firstResult.at("/result/httpStatus").asInt()).isEqualTo(201);
            assertThat(secondResult.at("/result/httpStatus").asInt()).isEqualTo(201);
            assertThat(secondResult.at("/result/body/text")).isEqualTo(firstResult.at("/result/body/text"));

            var verification = accepted(student, block + "/checks", Map.of("sessionId", session, "expectedEpoch", 1,
                    "throughOperationId", text(second, "operationId")));
            expect(request("GET", text(verification, "statusUrl"), outsider, null, null, false), 404);
            var result = operation(student, learner.id(), verification, "checkId", runtime, log);
            assertThat(result.at("/result/outcome").asText()).as("Зачёт: %s", result).isEqualTo("passed");
            assertThat(get(student, progress).path("completed").asBoolean()).isFalse();
            projector.drain();
            assertThat(get(student, progress).path("completed").asBoolean()).isTrue();
            var close = accepted(student, sessionPath + "/close", Map.of("expectedEpoch", 1));
            await("закрытие ученической среды", runtime, log, () -> labs.getOperation(learner.id(),
                    UUID.fromString(text(close, "operationId"))).stopConfirmed());
        } finally {
            stopSupervisor(runtime);
        }
    }

    private JsonNode accepted(Session owner, String path, Object payload) throws Exception {
        return body(expect(request("POST", path, owner, payload, UUID.randomUUID().toString(), true), 202));
    }

    private JsonNode operation(Session owner, UUID actor, JsonNode ticket, String idKey, Process runtime, Path log)
            throws Exception {
        UUID operation = UUID.fromString(text(ticket, idKey));
        await("завершение операции " + operation, runtime, log,
                () -> !List.of("queued", "running").contains(labs.getOperation(actor, operation).status()));
        var result = get(owner, text(ticket, "statusUrl"));
        assertThat(text(result, "status")).as("Операция: %s", result).isEqualTo("succeeded");
        return result;
    }

    private Process startSupervisor(Path log) throws Exception {
        var builder = new ProcessBuilder(javaExecutable(), "-cp", System.getProperty("analystgym.test.runtime.lib") + "/*",
                "ru.analystgym.labs.runtime.ApplicationsSupervisor");
        builder.environment().put("LABS_CONTROL_PORT", Integer.toString(port));
        builder.environment().put("LABS_CONTROL_SECRET", CONTROL_SECRET);
        builder.environment().put("LAB_REST_RESOURCE_EPOCH", "1");
        return builder.redirectErrorStream(true).redirectOutput(log.toFile()).start();
    }

    private void awaitHeartbeat(Process runtime, Path log) throws Exception {
        await("heartbeat supervisor", runtime, log, () -> db.sql("""
                SELECT online AND supervisor_seen_at>now()-interval '4 seconds'
                FROM lab_resources WHERE kind='rest'
                """).query(Boolean.class).optional().orElse(false));
    }

    private static void stopSupervisor(Process runtime) throws Exception {
        var children = runtime.descendants().toList();
        runtime.destroy();
        if (!runtime.waitFor(4, TimeUnit.SECONDS)) runtime.destroyForcibly();
        for (var child : children) if (child.isAlive()) child.destroyForcibly();
    }

    private ObjectNode read(String auth) {
        var payload = json.createObjectNode().put("method", "GET").put("path", "/applications").put("authSource", auth);
        payload.putArray("query");
        payload.putArray("headers");
        payload.putObject("body").put("mode", "none");
        return payload;
    }

    private LabCoordinator.Operation execute(UUID owner, UUID session, long epoch, ObjectNode request, boolean writes,
                                             Process supervisor, Path log) throws Exception {
        UUID id = labs.execute(owner, session, epoch, request, writes).operationId();
        await("выполнение HTTP " + request.path("method").asText(), supervisor, log,
                () -> !java.util.List.of("queued", "running").contains(labs.getOperation(owner, id).status()));
        var result = labs.getOperation(owner, id);
        assertThat(result.status()).as("Ответ supervisor: %s", result).isEqualTo("succeeded");
        return result;
    }

    private LabCoordinator.Context context(UUID owner) {
        UUID course = UUID.randomUUID(), lesson = UUID.randomUUID(), activity = UUID.randomUUID();
        UUID revision = UUID.randomUUID(), activityRevision = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_courses(id,slug,title,description,audience,outcomes) VALUES (?,?,'REST','','','[]')
                """).params(course, "rest-supervisor-" + course).update();
        db.sql("INSERT INTO lesson_documents(id,course_id,lesson_id,document) VALUES (?,?,?,'{}')")
                .params(revision, course, lesson).update();
        db.sql("INSERT INTO lesson_activities(id,kind,author_config) VALUES (?,'rest','{}')").param(activity).update();
        db.sql("""
                INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
                VALUES (?,?,'rest',0,'{}')
                """).params(activityRevision, activity).update();
        return new LabCoordinator.Context(owner, UUID.randomUUID(), revision, UUID.randomUUID(), activityRevision, REST, "learner");
    }

    private static String javaExecutable() {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
    }

    private static void await(String description, Process supervisor, Path log, BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(22).toNanos();
        while (supervisor.isAlive() && System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        throw new AssertionError(description + " не подтверждено\n" + Files.readString(log));
    }
}
