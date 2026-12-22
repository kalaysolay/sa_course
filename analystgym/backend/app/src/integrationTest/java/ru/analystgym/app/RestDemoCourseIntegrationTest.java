package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.flywaydb.core.Flyway;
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
import ru.analystgym.content.LessonDocuments;
import ru.analystgym.content.QuizSchema;
import ru.analystgym.content.RestDefinition;
import ru.analystgym.content.RestExercises;
import ru.analystgym.courses.CourseDrafts;
import ru.analystgym.identity.security.Roles;
import ru.analystgym.labs.LabCoordinator;

/** Проверяет обновление БД до демо-курса и его настоящие HTTP-тренажёры. */
@Testcontainers
@TestPropertySource(properties = {"labs.enabled=true", "labs.rest-enabled=true", "labs.control.local-enabled=true",
        "labs.control.managed-enabled=true", "labs.protection.watchdog-heartbeat-ms=1000"})
class RestDemoCourseIntegrationTest extends InteractiveLessonHttpTest {
    private static final String CONTROL_SECRET = UUID.randomUUID().toString();
    private static final String COURSE = id(1);
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        // Сначала реальная схема предыдущей версии: приложение должно применить только новую миграцию.
        Flyway.configure().dataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())
                .target("28").load().migrate();
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
        properties.add("labs.control.secret", () -> CONTROL_SECRET);
        properties.add("labs.control.runtime-classpath", () -> System.getProperty("analystgym.test.runtime.lib") + "/*");
    }

    @Autowired JdbcClient db;
    @Autowired Flyway flyway;
    @Autowired CourseDrafts drafts;
    @Autowired LessonDocuments documents;
    @Autowired QuizSchema quizzes;
    @Autowired RestDefinition restSchema;
    @Autowired RestExercises rest;
    @Autowired LabCoordinator labs;
    @Autowired ManagedRestRuntime managedRuntime;
    @Autowired ru.analystgym.courses.LearningProgressProjector projector;
    @TempDir Path logs;
    private final Map<String, String> cutoffs = new java.util.HashMap<>();

    /** Миграция создаёт точный состав, повторный старт не дублирует данные; оба эталона и ученические проверки работают. */
    @Test
    void migratesValidatesPublishesAndExecutesDemoCourse() throws Exception {
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        var draft = drafts.get(UUID.fromString(COURSE));
        int draftVersion = (int) draft.version();
        assertThat(draft.slug()).isEqualTo("rest-api-demo");
        assertThat(draft.currentReleaseId()).isNull();
        assertThat(draft.modules()).hasSize(1);
        assertThat(draft.modules().getFirst().lessons()).hasSize(3);
        for (int lesson = 11; lesson <= 13; lesson++) {
            var pinned = drafts.pinnedLesson(UUID.fromString(COURSE), UUID.fromString(id(lesson)));
            var parsed = documents.parse(pinned.lesson().id(), json.valueToTree(pinned.document()));
            assertThat(parsed.blocks()).hasSize(lesson == 11 ? 2 : 3);
            assertThat(parsed.blocks()).allMatch(block -> block.section().equals("lecture"));
            var publicDoc = documents.publicView(parsed);
            assertThat(json.writeValueAsString(publicDoc)).doesNotContain("correctOptionIds", "referenceActions", "fixtureRevisionId");
        }
        for (int revision : List.of(202, 203)) {
            var config = json.readTree(db.sql("SELECT author_config::text FROM lesson_activity_revisions WHERE id=?")
                    .param(UUID.fromString(id(revision))).query(String.class).single());
            var quiz = quizzes.parseDraft(config);
            quizzes.requireComplete(quiz);
            assertThat(quiz.questions()).hasSize(revision == 202 ? 2 : 3);
        }
        for (int revision : List.of(212, 213)) {
            var config = rest.revision(UUID.fromString(id(revision))).authorConfig();
            assertThat(restSchema.validate(config)).isEqualTo(UUID.fromString(id(302)));
            // Ни одно условие демо не показывает ученику общую техническую подсказку.
            assertThat(config.at("/checks/rules")).hasSize(10).allMatch(rule -> !rule.path("message").asText().isBlank());
        }

        var actor = account();
        setRole(actor, Roles.METHODIST);
        var author = login(actor.email());
        String coursePath = ADMIN + "/" + COURSE;
        assertThat(text(preflight(author, coursePath, draftVersion), "status")).isEqualTo("failed");
        var log = logs.resolve("demo-supervisor.log");
        var runtime = startSupervisor(log);
        try {
            await(runtime, log, () -> db.sql("SELECT online FROM lab_resources WHERE kind='rest'")
                    .query(Boolean.class).optional().orElse(false));
            for (int lesson : List.of(11, 13)) {
                String placement = id(lesson == 11 ? 402 : 408);
                var preview = create(author, "/api/admin/previews",
                        Map.of("expectedVersion", draftVersion, "courseId", COURSE, "lessonId", id(lesson)));
                var proof = operation(author, actor.id(), accepted(author, "/api/admin/previews/" + text(preview, "id")
                        + "/blocks/" + placement + "/rest-preflight", Map.of()), runtime, log);
                assertThat(proof.at("/result/outcome").asText()).as("Эталон урока %s: %s", lesson, proof).isEqualTo("passed");
            }
            var checked = preflight(author, coursePath, draftVersion);
            assertThat(text(checked, "status")).isEqualTo("passed");
            create(author, coursePath + "/releases", Map.of("expectedDraftVersion", draftVersion, "preflightId", text(checked, "id")));
            var preview = get(null, PUBLIC + "/rest-api-demo/preview-lessons/" + id(12));
            assertThat(preview.at("/document/blocks/1/quiz/questions").size()).isEqualTo(2);
            assertThat(preview.at("/document/blocks/2/type").asText()).isEqualTo("text");

            var learner = account();
            var student = login(learner.email());
            String run = text(create(student, PUBLIC + "/rest-api-demo/enrollments", Map.of()), "id");
            String authBlock = "/api/learning/runs/" + run + "/blocks/" + id(402);
            String authSession = start(student, learner.id(), authBlock, runtime, log);
            var config = rest.revision(UUID.fromString(id(212))).authorConfig();
            // Первое задание не предлагает добавлять query и заголовки, и настройка доходит до формы ученика.
            assertThat(json.valueToTree(restSchema.publicView(config)).path("fixedRows")).hasSize(2);
            // Выбирать формат тела новичку не нужно: у каждого запроса он один.
            assertThat(config.at("/steps/0/bodyModes").toString()).isEqualTo("[\"raw\"]");
            assertThat(config.at("/steps/1/bodyModes").toString()).isEqualTo("[\"none\"]");
            assertThat(config.at("/steps/0/editable")).contains(json.getNodeFactory().textNode("body"),
                    json.getNodeFactory().textNode("method"), json.getNodeFactory().textNode("path"));
            assertThat(config.at("/steps/1/editable")).contains(json.getNodeFactory().textNode("headers"));
            assertThat(config.at("/starter/body/mediaType").asText()).isEqualTo("application/json");
            assertThat(json.readTree(config.at("/starter/body/text").asText()).path("client_id").asText()).isEqualTo("demo-client");
            assertThat(rest.revision(UUID.fromString(id(206))).authorConfig().at("/starter/body/mediaType").asText())
                    .isEqualTo("application/x-www-form-urlencoded");
            assertThat(config.at("/steps/1/starter/pathTemplate").asText()).isEqualTo("/applications/1");
            var token = command(config.path("starter"), "none", null);
            var tokenDraft = token.deepCopy(); tokenDraft.remove("auth");
            var readDraft = command(config.at("/steps/1/starter"), "none", null); readDraft.remove("auth");
            String draftPath = authBlock + "/draft?stepId=";
            assertThat(put(student, draftPath + "token", Map.of("expectedVersion", 0,
                    "payload", Map.of("request", tokenDraft, "stepId", "token"))).path("version").asInt()).isOne();
            assertThat(put(student, draftPath + "read", Map.of("expectedVersion", 0,
                    "payload", Map.of("request", readDraft, "stepId", "read"))).path("version").asInt()).isOne();
            assertThat(get(student, draftPath + "token").at("/payload/request/path").asText()).isEqualTo("/token");
            assertThat(get(student, draftPath + "read").at("/payload/request/path").asText()).isEqualTo("/applications/1");
            // Незавершённое редактирование сохраняется; шлюз по-прежнему отклоняет такой запрос.
            var unfinished = tokenDraft.deepCopy();
            unfinished.put("path", "");
            ((ObjectNode) unfinished.path("body")).put("mediaType", "application/");
            assertThat(put(student, draftPath + "token", Map.of("expectedVersion", 1,
                    "payload", Map.of("request", unfinished, "stepId", "token"))).path("version").asInt()).isEqualTo(2);
            assertThat(get(student, draftPath + "token").at("/payload/request/path").asText()).isEmpty();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> restSchema.learnerRequest(unfinished,
                    restSchema.forStep(config, json.getNodeFactory().textNode("token")), "none"))
                    .isInstanceOf(ru.analystgym.content.LessonProblem.class);
            // Ошибка в редактируемом теле доходит до учебного API; ученик видит ответ и исправляет её.
            var wrongToken = token.deepCopy();
            ((ObjectNode) wrongToken.path("body")).put("text", token.at("/body/text").asText().replace("demo-secret", "wrong-secret"));
            var wrongDraft = wrongToken.deepCopy(); wrongDraft.remove("auth");
            assertThat(put(student, draftPath + "token", Map.of("expectedVersion", 2,
                    "payload", Map.of("request", wrongDraft, "stepId", "token"))).path("version").asInt()).isEqualTo(3);
            var rejected = execute(student, learner.id(), authSession, "token", wrongToken, runtime, log);
            assertThat(rejected.at("/result/httpStatus").asInt()).isEqualTo(400);
            assertThat(json.readTree(rejected.at("/result/body/text").asText()).path("error").asText()).isEqualTo("invalid_client");
            ((ObjectNode) wrongToken.path("body")).put("text", "{");
            assertThat(execute(student, learner.id(), authSession, "token", wrongToken, runtime, log)
                    .at("/result/httpStatus").asInt()).isEqualTo(400);
            var wrongMethod = token.deepCopy(); wrongMethod.put("method", "GET");
            assertThat(execute(student, learner.id(), authSession, "token", wrongMethod, runtime, log)
                    .at("/result/httpStatus").asInt()).isEqualTo(405);
            // Неизвестный маршрут проходит шлюз и возвращает HTTP 404 без требования Bearer.
            for (String typo : List.of("/tokenы", "/tokens")) {
                var missing = token.deepCopy(); missing.put("path", typo);
                var response = execute(student, learner.id(), authSession, "token", missing, runtime, log);
                assertThat(response.at("/result/httpStatus").asInt()).as(typo).isEqualTo(404);
                assertThat(response.at("/result/body/text").asText()).contains("not_found");
            }
            var issued = execute(student, learner.id(), authSession, "token", token, runtime, log);
            assertThat(issued.at("/result/httpStatus").asInt()).isEqualTo(200);
            var tokenBody = json.readTree(issued.at("/result/body/text").asText());
            assertThat(tokenBody.path("access_token").asText()).isEqualTo("[скрыт: токен текущей среды]");
            assertThat(tokenBody.path("token_type").asText()).isEqualTo("Bearer");
            assertThat(check(student, learner.id(), authBlock, authSession, runtime, log).at("/result/outcome").asText())
                    .isEqualTo("incorrect");

            var read = command(config.at("/referenceActions/1/request"), "none", null);
            assertThat(execute(student, learner.id(), authSession, "read", read, runtime, log)
                    .at("/result/httpStatus").asInt()).isEqualTo(401);
            var credentials = get(student, "/api/labs/sessions/" + authSession + "/credentials");
            read.set("auth", json.valueToTree(Map.of("mode", "bearer", "credentialRef", text(credentials, "readRef"))));
            assertThat(execute(student, learner.id(), authSession, "read", read, runtime, log)
                    .at("/result/httpStatus").asInt()).isEqualTo(200);
            assertThat(check(student, learner.id(), authBlock, authSession, runtime, log).at("/result/outcome").asText())
                    .isEqualTo("passed");
            close(student, learner.id(), authSession, runtime, log);

            String queryBlock = "/api/learning/runs/" + run + "/blocks/" + id(408);
            String querySession = start(student, learner.id(), queryBlock, runtime, log);
            var queryConfig = rest.revision(UUID.fromString(id(213))).authorConfig();
            assertThat(queryConfig.at("/starter/query")).hasSize(4);
            assertThat(queryConfig.at("/instructions").asText()).contains("APPROVED", "-id").doesNotContain("offset", "limit");
            execute(student, learner.id(), querySession, "filter", command(queryConfig.path("starter"), "none", null), runtime, log);
            var mistaken = check(student, learner.id(), queryBlock, querySession, runtime, log);
            assertThat(mistaken.at("/result/outcome").asText()).isEqualTo("incorrect");
            // Первой названа причина (не тот статус), а не её следствие в порядке или количестве заявок.
            String firstFailed = null;
            for (var row : mistaken.at("/result/feedback")) {
                if (firstFailed == null && "failed".equals(row.path("state").asText())) firstFailed = row.path("message").asText();
            }
            assertThat(firstFailed).isEqualTo("В ответе должны быть только одобренные заявки");
            var response = execute(student, learner.id(), querySession, "filter",
                    command(queryConfig.at("/referenceActions/0/request"), "none", null), runtime, log);
            var page = json.readTree(response.at("/result/body/text").asText());
            assertThat(page.path("total").asInt()).isEqualTo(3);
            assertThat(page.path("items")).hasSize(2);
            assertThat(page.at("/items/0/id").asInt()).isEqualTo(6);
            assertThat(page.at("/items/1/id").asInt()).isEqualTo(4);
            assertThat(check(student, learner.id(), queryBlock, querySession, runtime, log).at("/result/outcome").asText())
                    .isEqualTo("passed");
            close(student, learner.id(), querySession, runtime, log);

            // Полный прогон включает оба теста и подтверждение чтения, а не только успешный HTTP.
            for (int revision : List.of(202, 203)) {
                var configJson = json.readTree(db.sql("SELECT author_config::text FROM lesson_activity_revisions WHERE id=?")
                        .param(UUID.fromString(id(revision))).query(String.class).single());
                var answers = json.createObjectNode();
                var submitted = answers.putArray("answers");
                for (var question : configJson.path("questions")) {
                    submitted.addObject().put("questionId", question.path("id").asText())
                            .set("optionIds", question.path("correctOptionIds").deepCopy());
                }
                String placement = id(revision == 202 ? 404 : 407);
                assertThat(accepted(student, "/api/learning/runs/" + run + "/blocks/" + placement + "/checks", answers)
                        .path("outcome").asText()).isEqualTo("passed");
            }
            projector.drain();
            for (int lesson : List.of(11, 12, 13)) {
                String lessonPath = "/api/learning/runs/" + run + "/lessons/" + id(lesson);
                put(student, lessonPath + "/read", Map.of("readAcknowledged", true));
                assertThat(get(student, lessonPath).path("completed").asBoolean()).as("Урок %s завершён", lesson).isTrue();
            }
        } finally {
            long previous = labs.resourceStatus(ru.analystgym.labs.LabSettings.Kind.REST).epoch();
            runtime.stop();
            var stopped = labs.resourceStatus(ru.analystgym.labs.LabSettings.Kind.REST);
            assertThat(stopped.epoch()).isGreaterThan(previous);
            assertThat(stopped.invalidated()).isFalse();
        }
    }

    private ObjectNode command(JsonNode request, String mode, String credentialRef) {
        var command = restSchema.gatewayStarter(request, "none").put("kind", "rest");
        command.remove("authSource");
        var auth = command.putObject("auth").put("mode", mode);
        if (credentialRef != null) auth.put("credentialRef", credentialRef);
        return command;
    }

    private String start(Session student, UUID owner, String block, ManagedRestRuntime runtime, Path log) throws Exception {
        String session = text(accepted(student, block + "/lab-sessions", Map.of()), "id");
        await(runtime, log, () -> labs.get(owner, UUID.fromString(session)).status().equals("ready"));
        return session;
    }

    private JsonNode execute(Session student, UUID owner, String session, String step, JsonNode command,
                             ManagedRestRuntime runtime, Path log) throws Exception {
        var ticket = accepted(student, "/api/labs/sessions/" + session + "/operations",
                Map.of("expectedEpoch", 1, "stepId", step, "command", command));
        cutoffs.put(session, text(ticket, "operationId"));
        return operation(student, owner, ticket, runtime, log);
    }

    private JsonNode check(Session student, UUID owner, String block, String session, ManagedRestRuntime runtime, Path log) throws Exception {
        return operation(student, owner, accepted(student, block + "/checks",
                Map.of("sessionId", session, "expectedEpoch", 1, "throughOperationId", cutoffs.get(session))), runtime, log);
    }

    private void close(Session student, UUID owner, String session, ManagedRestRuntime runtime, Path log) throws Exception {
        var ticket = accepted(student, "/api/labs/sessions/" + session + "/close", Map.of("expectedEpoch", 1));
        await(runtime, log, () -> labs.getOperation(owner, UUID.fromString(text(ticket, "operationId"))).stopConfirmed());
    }

    private JsonNode accepted(Session actor, String path, Object payload) throws Exception {
        return body(expect(request("POST", path, actor, payload, UUID.randomUUID().toString(), true), 202));
    }

    private JsonNode operation(Session actor, UUID owner, JsonNode ticket, ManagedRestRuntime runtime, Path log) throws Exception {
        String key = ticket.has("operationId") ? "operationId" : "checkId";
        var operation = UUID.fromString(text(ticket, key));
        await(runtime, log, () -> !List.of("queued", "running").contains(labs.getOperation(owner, operation).status()));
        var result = get(actor, text(ticket, "statusUrl"));
        assertThat(text(result, "status")).as("Операция: %s", result).isEqualTo("succeeded");
        return result;
    }

    private ManagedRestRuntime startSupervisor(Path log) {
        // Запуск выполнен самим приложением; ручной ProcessBuilder здесь скрывал бы ошибку упаковки/настроек.
        assertThat(managedRuntime.isRunning()).isTrue();
        return managedRuntime;
    }

    private static void await(ManagedRestRuntime runtime, Path log, BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        while (System.nanoTime() < end) {
            assertThat(runtime.isRunning()).as("Supervisor остановлен").isTrue();
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        throw new AssertionError("Не дождались управляемого REST-рантайма");
    }

    private static String id(int suffix) {
        return "de000000-0000-4000-8000-" + String.format("%012d", suffix);
    }
}
