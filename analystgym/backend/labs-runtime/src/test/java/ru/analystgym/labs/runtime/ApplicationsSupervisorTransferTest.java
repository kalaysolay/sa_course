package ru.analystgym.labs.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.analystgym.labs.runtime.TargetRequests.JSON_MAPPER;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApplicationsSupervisorTransferTest {
    private static final int REQUEST_MAX = 131072;
    private static final int RESPONSE_MAX = 1048576;
    private static final int FILE_MAX = 786432;

    /** Отправка одного файла даёт настоящий Location, скачивание передаёт точные байты через закрытый DTO. */
    @Test
    void transfersMultipartAndDownloadAcrossRealTargetHttp() throws Exception {
        var target = target("bearer");
        try (var http = new ApplicationsSupervisorHttp()) {
            target.awaitStartup(http, until());
            byte[] source = "Вложение к заявке\nВторая строка\n".getBytes(StandardCharsets.UTF_8);
            var file = file("text/plain", source);
            var multipart = JSON_MAPPER.createObjectNode().put("mode", "multipart").put("title", "Макет заявки");
            multipart.set("file", file);

            var withoutToken = execute(target, http, "POST", "/applications/7/attachments", "none", multipart);
            assertThat(withoutToken.path("httpStatus").asInt()).isEqualTo(401);
            assertThat(header(withoutToken, "WWW-Authenticate")).startsWith("Bearer");
            assertThat(withoutToken.has("download")).isFalse();
            var readOnly = execute(target, http, "POST", "/applications/7/attachments", "session.read", multipart);
            assertThat(readOnly.path("httpStatus").asInt()).isEqualTo(403);

            var uploaded = execute(target, http, "POST", "/applications/7/attachments", "session.write", multipart);
            assertThat(uploaded.path("httpStatus").asInt()).isEqualTo(201);
            String downloadPath = header(uploaded, "Location");
            assertThat(downloadPath).isEqualTo("/attachments/1");
            var absent = execute(target, http, "GET", downloadPath, "none", empty());
            assertThat(absent.path("kind").asText()).isEqualTo("rest");
            assertThat(absent.path("httpStatus").asInt()).isEqualTo(401);
            assertThat(absent.path("body").path("text").asText()).contains("credentials_invalid");
            assertThat(absent.has("download")).isFalse();

            var received = execute(target, http, "GET", downloadPath, "session.read", empty());
            assertThat(received.path("httpStatus").asInt()).isEqualTo(200);
            assertThat(received.path("body").path("sizeBytes").asInt()).isEqualTo(source.length);
            assertThat(received.path("body").has("text")).isFalse();
            assertThat(received.path("body").has("bytesBase64")).isFalse();
            assertThat(header(received, "Content-Disposition")).startsWith("attachment");
            var download = received.path("download");
            assertThat(download.path("bytesBase64").asText()).isEqualTo(file.path("bytesBase64").asText());
            assertThat(download.path("sha256").asText()).isEqualTo(file.path("sha256").asText());
            assertThat(download.path("mediaType").asText()).isEqualTo("text/plain");

            var snapshot = target.inspect(http, "/_control/snapshot", until(), RESPONSE_MAX);
            assertThat(snapshot.path("attachments").size()).isEqualTo(1);
            assertThat(snapshot.path("attachments").get(0).path("checksum").asText())
                    .isEqualTo(file.path("sha256").asText());
            assertThat(snapshot.toString()).doesNotContain(file.path("bytesBase64").asText());
        } finally {
            assertThat(target.destroy(2000)).isTrue();
        }
    }

    /** Невалидные служебные байты блокируются до исходящего HTTP. Повтор UUID после исправления допустим. */
    @Test
    void verifiesFileDigestAndTransfersNonUtf8BinaryEcho() throws Exception {
        var target = target("none");
        try (var http = new ApplicationsSupervisorHttp()) {
            target.awaitStartup(http, until());
            var input = file("application/octet-stream", new byte[] {0, 1, (byte) 0xff, -2, (byte) 0x80})
                    .put("mode", "binary");
            UUID operation = UUID.randomUUID();
            var corrupt = input.deepCopy().put("sha256", "0".repeat(64));
            assertThatThrownBy(() -> target.execute(http, operation, command("POST", "/echo", "none", corrupt),
                    until(), REQUEST_MAX, RESPONSE_MAX, FILE_MAX)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> target.execute(http, operation, command("POST", "/echo", "none", input),
                    until(), 4, RESPONSE_MAX, FILE_MAX)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> target.execute(http, operation, command("POST", "/echo", "none", input.deepCopy()
                            .put("url", "https://example.net/file")), until(), REQUEST_MAX, RESPONSE_MAX, FILE_MAX))
                    .isInstanceOf(IllegalArgumentException.class);
            var refusedHeader = command("POST", "/echo", "none", input);
            refusedHeader.putArray("headers").addObject().put("name", "Authorization")
                    .put("value", "Bearer not-a-session-secret").put("enabled", true);
            assertThatThrownBy(() -> target.execute(http, operation, refusedHeader, until(), REQUEST_MAX, RESPONSE_MAX,
                    FILE_MAX)).isInstanceOf(IllegalArgumentException.class);

            var response = target.execute(http, operation, command("POST", "/echo", "none", input),
                    until(), REQUEST_MAX, RESPONSE_MAX, FILE_MAX);
            assertThat(response.path("httpStatus").asInt()).isEqualTo(200);
            var download = response.path("download");
            assertThat(download.path("mediaType").asText()).isEqualTo("application/octet-stream");
            assertThat(download.path("bytesBase64").asText()).isEqualTo(input.path("bytesBase64").asText());
            assertThat(download.path("sha256").asText()).isEqualTo(input.path("sha256").asText());
        } finally {
            assertThat(target.destroy(2000)).isTrue();
        }
    }

    /** Эталон по HTTP возвращает три отдельных события, один эффект повторного POST и закрытый снимок. */
    @Test
    void rehearsesIntentionalHttpActionsBeforeTakingSnapshot() throws Exception {
        var target = target("bearer");
        try (var http = new ApplicationsSupervisorHttp()) {
            target.awaitStartup(http, until());
            var settings = new ApplicationsSupervisor.Settings(1, "x".repeat(32), 1, 200, 500, 48, 5,
                    REQUEST_MAX, RESPONSE_MAX, FILE_MAX, 10000);
            var batch = JSON_MAPPER.createObjectNode();
            var actions = batch.putArray("actions");
            actions.addObject().put("stepId", "denied").set("request", createRequest("none", "rehearsal"));
            actions.addObject().put("stepId", "create").set("request", createRequest("session.write", "rehearsal"));
            actions.addObject().put("stepId", "repeat").set("request", createRequest("session.write", "rehearsal"));

            var result = ApplicationsSupervisorRehearsal.run(target, http, batch, settings, until(), () -> { });
            assertThat(result.path("kind").asText()).isEqualTo("rest_rehearsal");
            var journal = result.path("journal");
            assertThat(journal).hasSize(3);
            assertThat(journal.get(0).path("response").path("httpStatus").asInt()).isEqualTo(401);
            assertThat(journal.get(1).path("response").path("httpStatus").asInt()).isEqualTo(201);
            assertThat(journal.get(2).path("response").path("httpStatus").asInt()).isEqualTo(201);
            assertThat(header(journal.get(1).path("response"), "Location")).isEqualTo("/applications/8");
            assertThat(header(journal.get(2).path("response"), "Location")).isEqualTo("/applications/8");
            var operationIds = new HashSet<UUID>();
            for (var entry : journal) {
                operationIds.add(UUID.fromString(entry.path("operationId").asText()));
            }
            assertThat(operationIds).hasSize(3);
            assertThat(result.path("state").path("applications")).hasSize(2);
            assertThat(result.toString()).doesNotContain("writeToken", "bytesBase64");

            var tooMany = JSON_MAPPER.createObjectNode();
            var oversized = tooMany.putArray("actions");
            for (int i = 0; i < 11; i++) {
                oversized.addObject().put("stepId", "step-" + i)
                        .set("request", createRequest("session.write", "oversized-" + i));
            }
            assertThatThrownBy(() -> ApplicationsSupervisorRehearsal.run(target, http, tooMany, settings, until(), () -> { }))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("10 действий");
            assertThat(target.inspect(http, "/_control/snapshot", until(), RESPONSE_MAX).path("applications")).hasSize(2);
        } finally {
            assertThat(target.destroy(2000)).isTrue();
        }
    }

    /** Опечатка, включая кириллицу, получает подписанный HTTP 404, а служебные адреса не отправляются. */
    @Test
    void returns404ForUnknownLocalPaths() throws Exception {
        var target = target("bearer");
        try (var http = new ApplicationsSupervisorHttp()) {
            target.awaitStartup(http, until());
            for (String path : new String[]{"/tokenы", "/tokens", "/token%D1%8B", "/missing/resource", "/"}) {
                var response = execute(target, http, "POST", path, "none", empty());
                assertThat(response.path("httpStatus").asInt()).as(path).isEqualTo(404);
                assertThat(response.path("body").path("text").asText()).contains("not_found");
            }
            for (String path : new String[]{"https://example.test/", "//example.test/", "/../token", "/%2e%2e/token",
                    "/_control/credentials", "/%5Fcontrol/credentials", "/token?x=1", "/token#x", "/token%0a"}) {
                assertThatThrownBy(() -> execute(target, http, "POST", path, "none", empty()))
                        .as(path).isInstanceOf(IllegalArgumentException.class);
            }
            assertThat(execute(target, http, "GET", "/applications", "none", empty()).path("httpStatus").asInt()).isEqualTo(401);
            assertThat(execute(target, http, "GET", "/applications", "session.read", empty()).path("httpStatus").asInt()).isEqualTo(200);
        } finally {
            assertThat(target.destroy(2000)).isTrue();
        }
    }

    private ApplicationsSupervisorTarget target(String mode) throws Exception {
        var settings = JSON_MAPPER.createObjectNode().put("trainingAuth", mode);
        settings.putObject("fixture").putArray("applications").addObject().put("id", 7)
                .put("client", "Гость").put("product", "GYM").put("status", "NEW");
        return ApplicationsSupervisorTarget.start(UUID.randomUUID(), 1, settings, 48, REQUEST_MAX, FILE_MAX, 10000);
    }

    private static JsonNode execute(ApplicationsSupervisorTarget target, ApplicationsSupervisorHttp http, String method,
                                    String path, String auth, JsonNode body) throws Exception {
        return target.execute(http, UUID.randomUUID(), command(method, path, auth, body), until(),
                REQUEST_MAX, RESPONSE_MAX, FILE_MAX);
    }

    private static ObjectNode file(String media, byte[] bytes) throws Exception {
        return JSON_MAPPER.createObjectNode().put("mediaType", media)
                .put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                .put("bytesBase64", Base64.getEncoder().encodeToString(bytes));
    }

    private static ObjectNode command(String method, String path, String auth, JsonNode body) {
        var payload = JSON_MAPPER.createObjectNode().put("method", method).put("path", path).put("authSource", auth);
        payload.set("body", body);
        return payload;
    }

    private static ObjectNode createRequest(String auth, String key) {
        var body = JSON_MAPPER.createObjectNode().put("mode", "raw").put("mediaType", "application/json")
                .put("text", "{\"client\":\"Новое имя\",\"product\":\"GYM\"}");
        var request = command("POST", "/applications", auth, body);
        request.putArray("headers").addObject().put("name", "Idempotency-Key").put("value", key).put("enabled", true);
        return request;
    }

    private static JsonNode empty() {
        return JSON_MAPPER.createObjectNode().put("mode", "none");
    }

    private static String header(JsonNode response, String name) {
        for (var header : response.path("headers")) {
            if (name.equalsIgnoreCase(header.path("name").asText())) return header.path("value").asText();
        }
        return "";
    }

    private static Instant until() {
        return Instant.now().plusSeconds(8);
    }
}
