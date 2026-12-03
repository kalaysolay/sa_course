package ru.analystgym.labs.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Контракт настоящих HTTP-запросов в локальную учебную среду. */
class ApplicationsTargetTest {
    private static final String SECRET = "applications-test-control-secret-local-only";
    private static final ApplicationsTarget.Limits LIMITS =
            new ApplicationsTarget.Limits(1024, 32, 8192, 32, 32, 100, 10000, 256, 2048, 1024, 8);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    /** Учебные ключи повторяют создание, CRUD работает по фактическому состоянию сессии. */
    @Test
    void exercisesApplicationsOverHttp() throws Exception {
        UUID session = UUID.randomUUID();
        try (var target = new ApplicationsTarget(0, session, 1, "none", SECRET, LIMITS, null)) {
            var first = send(target, session, 1, "POST", "/applications", "{\"client\":\"Анна\",\"product\":\"GYM\"}",
                    Map.of("Content-Type", "application/json", "Idempotency-Key", "one"));
            assertThat(first.statusCode()).isEqualTo(201);
            assertThat(first.headers().firstValue("Location")).contains("/applications/1");
            var second = send(target, session, 1, "POST", "/applications", "{\"product\":\"GYM\",\"client\":\"Анна\"}",
                    Map.of("Content-Type", "application/json", "Idempotency-Key", "one"));
            assertThat(second.body()).isEqualTo(first.body());
            assertThat(send(target, session, 1, "POST", "/applications", "{\"client\":\"Иван\",\"product\":\"GYM\"}",
                    Map.of("Content-Type", "application/json", "Idempotency-Key", "one")).statusCode()).isEqualTo(409);
            assertThat(json(send(target, session, 1, "GET", "/applications?status=NEW&sort=-id", null, Map.of()))
                    .at("/total").asInt()).isOne();
            assertThat(send(target, session, 1, "GET", "/applications?page=1&page=2", null, Map.of()).statusCode()).isEqualTo(400);
            assertThat(json(send(target, session, 1, "POST", "/applications/1/submit", null, Map.of()))
                    .at("/status").asText()).isEqualTo("SUBMITTED");
            assertThat(json(send(target, session, 1, "PATCH", "/applications/1", "{\"status\":\"APPROVED\"}",
                    Map.of("Content-Type", "application/merge-patch+json"))).at("/status").asText()).isEqualTo("APPROVED");
            assertThat(send(target, session, 1, "PUT", "/applications/1", "{\"client\":\"Анна\",\"product\":\"GYM\",\"status\":\"NEW\"}",
                    Map.of("Content-Type", "application/json")).statusCode()).isEqualTo(200);
            String upload = "--training-file\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\nОригинал\r\n"
                    + "--training-file\r\nContent-Disposition: form-data; name=\"file\"; filename=\"sample.txt\"\r\n"
                    + "Content-Type: text/plain\r\n\r\nПервичный файл\r\n--training-file--\r\n";
            var attachment = send(target, session, 1, "POST", "/applications/1/attachments", upload,
                    Map.of("Content-Type", "multipart/form-data; boundary=training-file"));
            assertThat(attachment.statusCode()).isEqualTo(201);
            var file = send(target, session, 1, "GET", attachment.headers().firstValue("Location").orElseThrow(), null, Map.of());
            assertThat(file.statusCode()).isEqualTo(200);
            assertThat(file.body()).isEqualTo("Первичный файл");
            assertThat(file.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment;");
            assertThat(send(target, session, 1, "DELETE", "/applications/1", null, Map.of()).statusCode()).isEqualTo(204);
            assertThat(send(target, session, 1, "GET", "/applications/1", null, Map.of()).statusCode()).isEqualTo(404);
            assertThat(send(target, session, 1, "POST", "/echo", "x".repeat(1025),
                    Map.of("Content-Type", "application/octet-stream")).statusCode()).isEqualTo(413);
        }
    }

    /** Три вида учебных полномочий отличаются от подписи рантайма и служебного credentials API. */
    @Test
    void separatesTrainingCredentialsFromRuntimeContext() throws Exception {
        for (String mode : new String[]{"bearer", "basic", "api_key"}) {
            UUID session = UUID.randomUUID();
            try (var target = new ApplicationsTarget(0, session, 2, mode, SECRET, LIMITS, null)) {
                assertThat(send(target, session, 1, "GET", "/applications", null, Map.of()).statusCode()).isEqualTo(403);
                assertThat(send(target, session, 2, "GET", "/applications", null, Map.of()).statusCode()).isEqualTo(401);
                assertThat(send(target, session, 2, "GET", "/_control/credentials", null, Map.of()).statusCode()).isEqualTo(404);
                var reply = client.send(HttpRequest.newBuilder(base(target, "/_control/credentials"))
                        .header("X-Lab-Control", SECRET).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(reply.headers().firstValue("Cache-Control")).contains("no-store");
                var credentials = json(reply);
                Map<String, String> headers = switch (mode) {
                    case "bearer" -> Map.of("Authorization", "Bearer " + credentials.path("readToken").asText());
                    case "basic" -> {
                        String pair = credentials.path("username").asText() + ":" + credentials.path("password").asText();
                        yield Map.of("Authorization", "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
                    }
                    default -> Map.of("X-API-Key", credentials.path("apiKey").asText());
                };
                assertThat(send(target, session, 2, "GET", "/applications", null, headers).statusCode()).isEqualTo(200);
                if (mode.equals("bearer")) {
                    assertThat(send(target, session, 2, "POST", "/applications", null, headers).statusCode()).isEqualTo(403);
                }
            }
        }
    }

    /** OAuth выдаёт рабочий токен с ограниченным scope, изолированный от соседней среды и нового epoch. */
    @Test
    void issuesOAuthTokenForSignedTrainingSession() throws Exception {
        UUID session = UUID.randomUUID();
        UUID otherSession = UUID.randomUUID();
        String form = "grant_type=client_credentials&client_id=demo-client&client_secret=demo-secret&scope=read";
        var headers = Map.of("Content-Type", "application/x-www-form-urlencoded");
        try (var target = new ApplicationsTarget(0, session, 1, "bearer", SECRET, LIMITS, null);
             var other = new ApplicationsTarget(0, otherSession, 1, "bearer", SECRET, LIMITS, null);
             var reset = new ApplicationsTarget(0, session, 2, "bearer", SECRET, LIMITS, null)) {
            var response = send(target, session, 1, "POST", "/token", form, headers);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
            var token = json(response);
            assertThat(token.path("token_type").asText()).isEqualTo("Bearer");
            assertThat(token.path("scope").asText()).isEqualTo("read");
            assertThat(token.path("access_token").asText()).hasSize(32);
            var bearer = Map.of("Authorization", "Bearer " + token.path("access_token").asText());
            assertThat(send(target, session, 1, "GET", "/applications", null, bearer).statusCode()).isEqualTo(200);
            assertThat(send(target, session, 1, "POST", "/applications", null, bearer).statusCode()).isEqualTo(403);
            assertThat(send(reset, session, 2, "GET", "/applications", null, bearer).statusCode()).isEqualTo(401);
            // Соседняя среда не принимает ни контекст, ни значение токена первой среды.
            assertThat(send(other, session, 1, "GET", "/applications", null, bearer).statusCode()).isEqualTo(403);
            assertThat(send(other, otherSession, 1, "GET", "/applications", null, bearer).statusCode()).isEqualTo(401);
            var write = json(send(target, session, 1, "POST", "/token", form.replace("scope=read", "scope=read+write"), headers));
            assertThat(send(target, session, 1, "POST", "/applications", "{\"client\":\"Анна\",\"product\":\"GYM\"}",
                    Map.of("Content-Type", "application/json", "Idempotency-Key", "oauth-create",
                            "Authorization", "Bearer " + write.path("access_token").asText())).statusCode()).isEqualTo(201);
        }
    }

    /** Неверные реквизиты/формы не дают токен; endpoint доступен только через подписанный контекст. */
    @Test
    void rejectsInvalidOAuthRequests() throws Exception {
        UUID session = UUID.randomUUID();
        String form = "grant_type=client_credentials&client_id=demo-client&client_secret=demo-secret";
        var headers = Map.of("Content-Type", "application/x-www-form-urlencoded");
        try (var target = new ApplicationsTarget(0, session, 1, "bearer", SECRET, LIMITS, null)) {
            for (var invalid : Map.of(
                    form.replace("demo-secret", "wrong"), "invalid_client",
                    form.replace("client_credentials", "password"), "unsupported_grant_type",
                    form + "&scope=admin", "invalid_scope",
                    form + "&client_id=another", "invalid_request",
                    form + "&scope=%ZZ", "invalid_request").entrySet()) {
                var response = send(target, session, 1, "POST", "/token", invalid.getKey(), headers);
                assertThat(response.statusCode()).isEqualTo(400);
                assertThat(json(response).path("error").asText()).isEqualTo(invalid.getValue());
                assertThat(json(response).has("access_token")).isFalse();
            }
            assertThat(send(target, session, 1, "GET", "/token", null, Map.of()).statusCode()).isEqualTo(405);
            var bearerAtToken = send(target, session, 1, "POST", "/token", form,
                    Map.of("Content-Type", "application/x-www-form-urlencoded", "Authorization", "Bearer previous-token"));
            assertThat(bearerAtToken.statusCode()).isEqualTo(400);
            assertThat(json(bearerAtToken).path("error").asText()).isEqualTo("invalid_request");
            assertThat(send(target, session, 1, "POST", "/token", "{}", Map.of("Content-Type", "application/json"))
                    .statusCode()).isEqualTo(400);
            assertThat(client.send(HttpRequest.newBuilder(base(target, "/token")).header("Content-Type", headers.get("Content-Type"))
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        }
    }

    /** JSON из raw-редактора выдаёт рабочий токен; неверные типы и повторные ключи отклоняются. */
    @Test
    void issuesTokenFromRawJson() throws Exception {
        UUID session = UUID.randomUUID();
        String body = """
                {"grant_type":"client_credentials","client_id":"demo-client","client_secret":"demo-secret","scope":"read"}
                """;
        var headers = Map.of("Content-Type", "application/json; charset=utf-8");
        try (var target = new ApplicationsTarget(0, session, 1, "bearer", SECRET, LIMITS, null)) {
            var response = send(target, session, 1, "POST", "/token", body, headers);
            assertThat(response.statusCode()).isEqualTo(200);
            String token = json(response).path("access_token").asText();
            assertThat(send(target, session, 1, "GET", "/applications", null,
                    Map.of("Authorization", "Bearer " + token)).statusCode()).isEqualTo(200);
            for (String invalid : List.of("[]", "{", body.replace("\"read\"", "123"),
                    body.replace("\"read\"", "null"), body.replace("\"scope\":", "\"scope\":\"read\",\"scope\":"),
                    body.replace("demo-secret", "wrong"))) {
                assertThat(send(target, session, 1, "POST", "/token", invalid, headers).statusCode()).isEqualTo(400);
            }
            assertThat(send(target, session, 1, "POST", "/token", body,
                    Map.of("Content-Type", "text/plain")).statusCode()).isEqualTo(415);
        }
    }

    private HttpResponse<String> send(ApplicationsTarget target, UUID session, int epoch, String method, String path,
                                      String body, Map<String, String> headers) throws Exception {
        String id = UUID.randomUUID().toString();
        String deadline = String.valueOf(System.currentTimeMillis() + 5000);
        String version = String.valueOf(epoch);
        String signature = TargetAuth.signature(SECRET, method, path, id, session.toString(), version, deadline);
        var request = HttpRequest.newBuilder(base(target, path)).timeout(Duration.ofSeconds(8))
                .header("X-Lab-Operation-Id", id).header("X-Lab-Session-Id", session.toString())
                .header("X-Lab-Epoch", version).header("X-Lab-Deadline", deadline).header("X-Lab-Signature", signature)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(request::header);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static URI base(ApplicationsTarget target, String path) { return URI.create("http://127.0.0.1:" + target.port() + path); }
    private static JsonNode json(HttpResponse<String> response) throws Exception {
        return TargetRequests.JSON_MAPPER.readTree(response.body());
    }
}
