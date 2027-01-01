package ru.analystgym.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.analystgym.identity.repo.UserRepository;
import ru.analystgym.identity.security.Roles;

import static org.assertj.core.api.Assertions.assertThat;

/** Редакторская и опубликованные уроки через HTTP, настоящую сессию, CSRF и PostgreSQL. */
@Testcontainers
class InteractiveLessonsIntegrationTest extends InteractiveLessonHttpTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
    }

    /** Для записи нужна текущая редакторская роль и CSRF, включая повтор принятой команды. */
    @Test
    void authorRoleAndCsrfAreCheckedBeforeIdempotencyReplay() throws Exception {
        var staff = account();
        setRole(staff, Roles.METHODIST);
        var author = login(staff.email());
        var payload = coursePayload();
        String key = UUID.randomUUID().toString();

        expect(request("POST", ADMIN, author, payload, key, false), 403);
        String id = text(body(expect(request("POST", ADMIN, author, payload, key, true), 201)), "id");

        var reordered = new LinkedHashMap<String, Object>();
        reordered.put("outcomes", payload.get("outcomes"));
        reordered.put("description", payload.get("description"));
        reordered.put("audience", payload.get("audience"));
        reordered.put("title", payload.get("title"));
        reordered.put("slug", payload.get("slug"));
        var replay = body(expect(request("POST", ADMIN, author, reordered, key, true), 201));
        assertThat(text(replay, "id")).isEqualTo(id);

        reordered.put("title", "Другое название");
        expect(request("POST", ADMIN, author, reordered, key, true), 409);

        setRole(staff, Roles.LLM_ADMIN);
        expect(request("GET", ADMIN + "/" + id + "/draft", author, null, null, false), 403);
        expect(request("POST", ADMIN, author, payload, key, true), 403);
    }

    /** Черновик сохраняется между сессиями, но гость читает только состав опубликованного preview. */
    @Test
    void guestSeesOnlyPublishedPreviewAndDraftEditCannotChangeRelease() throws Exception {
        var staff = account();
        setRole(staff, Roles.METHODIST);
        var author = login(staff.email());
        var course = createCourse(author);
        String courseId = text(course, "id");
        String adminCourse = ADMIN + "/" + courseId;
        String publicCourse = PUBLIC + "/" + courseId;
        var module = createModule(author, adminCourse, version(course), "Первый модуль", 0);
        var lesson = createLesson(author, adminCourse, module.version(), module.id(), true, 0);
        String lessonId = lesson.id();
        String docPath = adminCourse + "/lessons/" + lessonId + "/document";
        String previewPath = publicCourse + "/preview-lessons/" + lessonId;
        String placementId = UUID.randomUUID().toString();
        var initial = document(lessonId, placementId, "Первоначальная лекция");

        var saved = put(author, docPath, Map.of("expectedVersion", lesson.version(), "document", initial));
        assertThat(version(saved)).isGreaterThan(lesson.version());
        expect(request("GET", publicCourse, null, null, null, false), 404);
        expect(request("GET", previewPath, null, null, null, false), 404);

        var secondBrowser = login(staff.email());
        assertThat(get(secondBrowser, docPath).path("document")).isEqualTo(initial);
        expect(request("PUT", docPath, secondBrowser,
                Map.of("expectedVersion", lesson.version(), "document", initial), null, true), 409);

        var preflight = preflight(author, adminCourse, version(saved));
        assertThat(text(preflight, "status")).isEqualTo("passed");
        var release = create(author, adminCourse + "/releases", Map.of(
                "expectedDraftVersion", version(saved), "preflightId", text(preflight, "id")));
        assertThat(text(get(null, publicCourse), "releaseId")).isEqualTo(text(release, "id"));
        assertThat(get(null, previewPath).path("document")).isEqualTo(initial);
        String lessonPath = publicCourse + "/lessons/" + lessonId;
        var student = login(account().email());
        assertThat(get(student, lessonPath).path("document")).isEqualTo(initial);

        int currentVersion = version(get(secondBrowser, adminCourse + "/draft"));
        var changed = document(lessonId, placementId, "Новая лекция в черновике");
        var edited = put(secondBrowser, docPath, Map.of("expectedVersion", currentVersion, "document", changed));
        expect(request("POST", adminCourse + "/releases", secondBrowser, Map.of(
                "expectedDraftVersion", currentVersion, "preflightId", text(preflight, "id")),
                UUID.randomUUID().toString(), true), 409);
        assertThat(get(null, previewPath).path("document")).isEqualTo(initial);
        assertThat(get(student, lessonPath).path("document")).isEqualTo(initial);

        var nextPreflight = preflight(author, adminCourse, version(edited));
        var next = create(author, adminCourse + "/releases", Map.of(
                "expectedDraftVersion", version(edited), "preflightId", text(nextPreflight, "id")));
        assertThat(text(next, "id")).isNotEqualTo(text(release, "id"));
        assertThat(get(student, lessonPath).path("document")).isEqualTo(changed);
        assertThat(get(author, adminCourse + "/releases").toString()).contains(
                text(release, "id"), "Первоначальная лекция", text(next, "id"), "Новая лекция в черновике");
    }

    /** Перенос сохраняет ID, копирование создаёт независимые ID, неполный порядок отвергается. */
    @Test
    void movingLessonPreservesPlacementAndCloningCreatesNewIdentity() throws Exception {
        var staff = account();
        setRole(staff, Roles.METHODIST);
        var author = login(staff.email());
        var course = createCourse(author);
        String path = ADMIN + "/" + text(course, "id");
        var first = createModule(author, path, version(course), "Первый модуль", 0);
        var second = createModule(author, path, first.version(), "Второй модуль", 1);
        String firstId = first.id();
        String secondId = second.id();
        var lesson = createLesson(author, path, second.version(), firstId, false, 0);
        String lessonId = lesson.id();
        String original = path + "/lessons/" + lessonId;
        String placementId = UUID.randomUUID().toString();
        var doc = document(lessonId, placementId, "Лекция для переноса");
        var saved = put(author, original + "/document", Map.of("expectedVersion", lesson.version(), "document", doc));

        var incomplete = Map.of("expectedVersion", version(saved), "modules", List.of(
                Map.of("id", firstId, "lessonIds", List.of()), Map.of("id", secondId, "lessonIds", List.of())));
        assertThat(request("PUT", path + "/order", author, incomplete, null, true).statusCode()).isIn(400, 422);

        var moved = put(author, path + "/order", Map.of("expectedVersion", version(saved), "modules", List.of(
                Map.of("id", secondId, "lessonIds", List.of(lessonId)),
                Map.of("id", firstId, "lessonIds", List.of()))));
        var draft = get(author, path + "/draft");
        assertThat(draft.at("/modules/0/id").asText()).isEqualTo(secondId);
        assertThat(draft.at("/modules/0/lessons/0/id").asText()).isEqualTo(lessonId);
        assertThat(get(author, original + "/document").path("document")).isEqualTo(doc);

        var copy = create(author, original + "/clone", Map.of(
                "expectedVersion", version(moved), "moduleId", firstId, "position", 0));
        String copyId = text(module(copy, firstId).path("lessons").path(0), "id");
        assertThat(copyId).isNotEqualTo(lessonId);
        var copiedDoc = get(author, path + "/lessons/" + copyId + "/document").path("document");
        assertThat(text(copiedDoc, "lessonId")).isEqualTo(copyId);
        assertThat(copiedDoc.at("/blocks/0/id").asText()).isNotBlank().isNotEqualTo(placementId);
        assertThat(copiedDoc.at("/blocks/0/content")).isEqualTo(doc.at("/blocks/0/content"));
    }

    /** Публикация пустой программы не создаёт релиз, а preflight возвращает адресные ошибки. */
    @Test
    void invalidPreflightDoesNotPublishCourse() throws Exception {
        var staff = account();
        setRole(staff, Roles.METHODIST);
        var author = login(staff.email());
        var course = createCourse(author);
        String id = text(course, "id");
        var preflight = preflight(author, ADMIN + "/" + id, version(course));
        assertThat(text(preflight, "status")).isEqualTo("failed");
        assertThat(preflight.at("/fieldErrors/0/path").asText()).isNotBlank();
        expect(request("GET", PUBLIC + "/" + id, null, null, null, false), 404);
    }

    /** Один ключ из двух вкладок создаёт ровно один курс, даже если обе команды пришли одновременно. */
    @Test
    void concurrentCreateCommandsWithSameKeyReturnOneCourse() throws Exception {
        var staff = account();
        setRole(staff, Roles.METHODIST);
        var author = login(staff.email());
        var payload = coursePayload();
        String key = UUID.randomUUID().toString();
        var ready = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            Callable<String> submit = () -> {
                ready.await();
                var response = expect(request("POST", ADMIN, author, payload, key, true), 201);
                return text(body(response), "id");
            };
            var first = workers.submit(submit);
            var second = workers.submit(submit);
            ready.countDown();
            assertThat(second.get()).isEqualTo(first.get());
        }
    }

    /** Старое и вложенное richtext-изображение закрыты до релиза; неверный файл блокирует публикацию. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void mediaBecomesReadableOnlyWhenPublishedInPreview(boolean richtext) throws Exception {
        var staff = account();
        setRole(staff, Roles.METHODIST);
        var author = login(staff.email());
        var course = createCourse(author);
        String courseId = text(course, "id");
        String adminCourse = ADMIN + "/" + courseId;
        var module = createModule(author, adminCourse, version(course), "Модуль с изображением", 0);
        var lesson = createLesson(author, adminCourse, module.version(), module.id(), true, 0);
        String lessonId = lesson.id();
        String docPath = adminCourse + "/lessons/" + lessonId + "/document";

        var doc = document(lessonId, UUID.randomUUID().toString(), "Прочитайте, затем рассмотрите рисунок");
        var blocks = (ArrayNode) doc.path("blocks");
        var image = blocks.addObject().put("id", UUID.randomUUID().toString())
                .put("type", "image").put("section", "lecture").putObject("content")
                .put("alt", "Схема занятия").put("assetId", UUID.randomUUID().toString());
        if (richtext) {
            var richBlock = (com.fasterxml.jackson.databind.node.ObjectNode) blocks.get(1);
            richBlock.put("type", "text");
            var richContent = json.createObjectNode().put("format", "richtext");
            var callout = richContent.putObject("doc").put("type", "doc").putArray("content")
                    .addObject().put("type", "callout");
            callout.putObject("attrs").put("style", "note");
            // Ссылка живёт глубоко в тексте, но должна попасть в общий preflight и ACL релиза.
            callout.putArray("content").addObject().put("type", "mediaImage").set("attrs", image);
            richBlock.set("content", richContent);
        }
        var invalid = put(author, docPath, Map.of("expectedVersion", lesson.version(), "document", doc));
        var invalidCheck = preflight(author, adminCourse, version(invalid));
        assertThat(text(invalidCheck, "status")).isEqualTo("failed");
        assertThat(invalidCheck.at("/fieldErrors/0/path").asText()).contains("assetId");

        var output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB), "png", output)).isTrue();
        byte[] png = output.toByteArray();
        var uploaded = upload(author, "diagram.png", "image/png", png);
        assertThat(text(uploaded, "state")).isEqualTo("ready");
        assertThat(text(uploaded, "mimeType")).isEqualTo("image/png");
        String assetId = text(uploaded, "id");
        String assetPath = "/api/assets/" + assetId + "/content";
        expect(request("GET", assetPath, null, null, null, false), 404);

        image.put("assetId", assetId);
        int chunkBoundary = 1024 * 1024;
        byte[] textFile = new byte[chunkBoundary + 2];
        Arrays.fill(textFile, (byte) 'a');
        textFile[chunkBoundary - 1] = 'b';
        textFile[chunkBoundary] = 'c';
        var handout = upload(author, "handout.txt", "text/plain", textFile);
        String handoutPath = "/api/assets/" + text(handout, "id") + "/content";
        blocks.addObject().put("id", UUID.randomUUID().toString()).put("type", "material")
                .put("section", "materials").putObject("content").put("title", "Материал к уроку")
                .put("assetId", text(handout, "id"));
        var saved = put(author, docPath, Map.of("expectedVersion", version(invalid), "document", doc));
        var check = preflight(author, adminCourse, version(saved));
        assertThat(text(check, "status")).isEqualTo("passed");
        create(author, adminCourse + "/releases", Map.of(
                "expectedDraftVersion", version(saved), "preflightId", text(check, "id")));

        assertThat(get(null, PUBLIC + "/" + courseId + "/preview-lessons/" + lessonId).path("document"))
                .isEqualTo(doc);
        var mediaRequest = HttpRequest.newBuilder(uri(assetPath)).timeout(Duration.ofSeconds(15)).GET().build();
        var media = http.send(mediaRequest, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(media.statusCode()).isEqualTo(200);
        assertThat(media.headers().firstValue("Content-Type")).hasValue("image/png");
        assertThat(media.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(media.body()).isEqualTo(png);

        var rangeRequest = HttpRequest.newBuilder(uri(assetPath)).timeout(Duration.ofSeconds(15))
                .header("Range", "bytes=1-3").GET().build();
        var range = http.send(rangeRequest, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(range.statusCode()).isEqualTo(206);
        assertThat(range.headers().firstValue("Content-Range")).hasValue("bytes 1-3/" + png.length);
        assertThat(range.body()).isEqualTo(Arrays.copyOfRange(png, 1, 4));

        String handoutRange = "bytes=" + (chunkBoundary - 1) + "-" + chunkBoundary;
        var handoutRequest = HttpRequest.newBuilder(uri(handoutPath)).timeout(Duration.ofSeconds(15))
                .header("Range", handoutRange).GET().build();
        var partialHandout = http.send(handoutRequest, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(partialHandout.statusCode()).isEqualTo(206);
        assertThat(partialHandout.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment");
        assertThat(partialHandout.body()).containsExactly((byte) 'b', (byte) 'c');
    }

}

/** Общие авторские шаги и реальный HTTP-клиент с тем же CSRF, что в браузере. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "features.interactive-lessons-enabled=true",
        "app.google.enabled=false", "app.mail.enabled=false",
        "review.queue.enabled=false", "quality.recheck.enabled=false",
        "content.lessons.completion-initial-delay-ms=3600000",
        "labs.retention.check-cleanup-initial-ms=3600000", "labs.retention.operation-cleanup-initial-ms=3600000",
        "ratelimit.register-per-min=1000", "ratelimit.login-per-min=1000"
})
abstract class InteractiveLessonHttpTest {
    static final String ADMIN = "/api/admin/courses";
    static final String PUBLIC = "/api/courses";
    private static final String PASSWORD = "integration-example-123";

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;

    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    Map<String, Object> coursePayload() {
        return Map.of("slug", "integration-" + UUID.randomUUID(), "title", "Основы аналитики",
                "description", "Описание учебного курса", "audience", "Аналитики",
                "outcomes", List.of("Моделировать требования"));
    }

    JsonNode createCourse(Session author) throws Exception {
        return create(author, ADMIN, coursePayload());
    }

    Created createModule(Session author, String course, int version, String title, int position)
            throws Exception {
        var draft = create(author, course + "/modules", Map.of(
                "expectedVersion", version, "title", title, "position", position));
        return new Created(text(draft.path("modules").path(position), "id"), version(draft));
    }

    Created createLesson(Session author, String course, int version, String moduleId, boolean preview,
                                  int position) throws Exception {
        var draft = create(author, course + "/lessons", Map.of(
                "expectedVersion", version, "moduleId", moduleId, "title", "Первый урок",
                "objective", "Разобрать пример", "durationMinutes", 10, "preview", preview, "position", position));
        return new Created(text(module(draft, moduleId).path("lessons").path(position), "id"), version(draft));
    }

    static JsonNode module(JsonNode draft, String moduleId) {
        for (var module : draft.path("modules")) {
            if (moduleId.equals(text(module, "id"))) {
                return module;
            }
        }
        throw new AssertionError("Модуль отсутствует в черновике: " + moduleId);
    }

    JsonNode document(String lessonId, String placementId, String source) {
        return json.valueToTree(Map.of("schemaVersion", 1, "lessonId", lessonId, "blocks", List.of(
                Map.of("id", placementId, "type", "text", "section", "lecture",
                        "content", Map.of("format", "markdown", "source", source)))));
    }

    JsonNode preflight(Session author, String course, int version) throws Exception {
        var response = body(expect(request("POST", course + "/preflights", author,
                Map.of("expectedVersion", version), UUID.randomUUID().toString(), true), 202));
        String statusUrl = text(response, "statusUrl");
        for (int attempt = 0; attempt < 40; attempt++) {
            var current = get(author, statusUrl);
            if (List.of("passed", "failed").contains(text(current, "status"))) {
                return current;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Preflight не завершился: " + statusUrl);
    }

    Account account() throws Exception {
        String email = UUID.randomUUID() + "@example.com";
        var registered = expect(request("POST", "/api/auth/register", csrfSession(),
                Map.of("email", email, "password", PASSWORD, "name", "Участник проверки", "consent", true, "terms", true), null, true), 201);
        return new Account(email, UUID.fromString(text(body(registered), "id")));
    }

    void setRole(Account account, String role) {
        var user = users.findById(account.id()).orElseThrow();
        user.setRole(role);
        users.saveAndFlush(user);
    }

    Session login(String email) throws Exception {
        var session = csrfSession();
        var response = expect(request("POST", "/api/auth/login", session,
                Map.of("email", email, "password", PASSWORD), null, true), 200);
        return new Session(session.cookie() + "; " + cookie(response, "ag_access"), session.csrf());
    }

    private Session csrfSession() throws Exception {
        var response = expect(request("GET", "/api/auth/csrf", null, null, null, false), 200);
        return new Session(cookie(response, "XSRF-TOKEN"), text(body(response), "token"));
    }

    JsonNode create(Session session, String path, Object payload) throws Exception {
        return body(expect(request("POST", path, session, payload, UUID.randomUUID().toString(), true), 201));
    }

    JsonNode put(Session session, String path, Object payload) throws Exception {
        return body(expect(request("PUT", path, session, payload, null, true), 200));
    }

    JsonNode get(Session session, String path) throws Exception {
        return body(expect(request("GET", path, session, null, null, false), 200));
    }

    JsonNode upload(Session session, String filename, String mime, byte[] bytes) throws Exception {
        String boundary = "lesson-test-" + UUID.randomUUID();
        String headers = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\n"
                + "author_content\r\n--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: " + mime + "\r\n\r\n";
        var upload = HttpRequest.newBuilder(uri("/api/assets/uploads"))
                .timeout(Duration.ofSeconds(15))
                .header("Cookie", session.cookie())
                .header("X-XSRF-TOKEN", session.csrf())
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(BodyPublishers.concat(BodyPublishers.ofString(headers), BodyPublishers.ofByteArray(bytes),
                        BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")))
                .build();
        return body(expect(http.send(upload, HttpResponse.BodyHandlers.ofString()), 201));
    }

    HttpResponse<String> request(String method, String path, Session session, Object payload,
                                         String key, boolean sendCsrf) throws Exception {
        var builder = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(15));
        if (session != null) {
            builder.header("Cookie", session.cookie());
            if (sendCsrf) {
                builder.header("X-XSRF-TOKEN", session.csrf());
            }
        }
        if (key != null) {
            builder.header("Idempotency-Key", key);
        }
        if (payload == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    static HttpResponse<String> expect(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as("%s %s: %s", response.request().method(), response.uri(), response.body())
                .isEqualTo(status);
        return response;
    }

    private static String cookie(HttpResponse<String> response, String name) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith(name + "="))
                .map(value -> value.split(";", 2)[0])
                .findFirst().orElseThrow();
    }

    JsonNode body(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body());
    }

    static int version(JsonNode value) {
        assertThat(value.path("version").isIntegralNumber()).as("Версия для %s", value).isTrue();
        return value.path("version").intValue();
    }

    static String text(JsonNode value, String field) {
        String text = value.path(field).asText();
        assertThat(text).as("Поле %s в %s", field, value).isNotBlank();
        return text;
    }

    record Account(String email, UUID id) { }

    record Created(String id, int version) { }

    record Session(String cookie, String csrf) { }
}
