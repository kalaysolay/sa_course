package ru.analystgym.labs.runtime;

import static ru.analystgym.labs.runtime.TargetRequests.JSON_MAPPER;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Локальный provisioner управляет только фиксированным applications@1 и его дочерним JVM. */
final class ApplicationsSupervisorTarget {
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> TRAINING = Set.of("none", "bearer", "basic", "api_key");
    private static final Set<String> HEADERS = Set.of("accept", "idempotency-key", "x-correlation-id", "x-trace-id");
    private static final List<String> RESPONSE_HEADERS = List.of("Content-Type", "Location", "X-Request-Id",
            "WWW-Authenticate", "Allow", "Content-Disposition", "Cache-Control", "Pragma");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UUID sessionId;
    private final long epoch;
    private final JsonNode settings;
    private final String secret;
    private final Process process;
    private final Path fixtureFile;
    private int port;
    private JsonNode credentials;

    static ApplicationsSupervisorTarget start(UUID sessionId, long epoch, JsonNode settings, int heapMb,
                                               int requestBytes, int fileBytes, int targetDeadlineMs) throws IOException {
        var fixture = settings == null ? null : settings.get("fixture");
        String training = settings == null ? "" : settings.path("trainingAuth").asText();
        if (!TRAINING.contains(training) || fixture == null || !fixture.isObject()
                || !fixture.path("applications").isArray() || fixture.size() != 1) {
            throw new IllegalArgumentException("Нужна валидированная стартовая фикстура REST");
        }
        byte[] serialized = JSON_MAPPER.writeValueAsBytes(fixture);
        if (serialized.length > 1_048_576) throw new IllegalArgumentException("Фикстура REST выходит за лимит");
        byte[] key = new byte[32];
        RANDOM.nextBytes(key);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(key);
        Path file = Files.createTempFile("analystgym-applications-", ".json");
        try {
            Files.write(file, serialized);
            var process = new ProcessBuilder(javaExecutable(), "-Xmx" + heapMb + "m", "-XX:ActiveProcessorCount=1",
                    "-cp", childClasspath(), ApplicationsTarget.class.getName())
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            var env = process.environment();
            env.keySet().removeIf(keyName -> !Set.of("SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR")
                    .contains(keyName.toUpperCase(Locale.ROOT)));
            env.put("LAB_TARGET_SESSION_ID", sessionId.toString());
            env.put("LAB_TARGET_EPOCH", Long.toString(epoch));
            env.put("LAB_TARGET_PORT", "0");
            env.put("LAB_TARGET_AUTH", training);
            env.put("LAB_TARGET_CONTROL_SECRET", secret);
            env.put("LAB_TARGET_FIXTURE_FILE", file.toString());
            env.put("LAB_TARGET_REQUEST_BYTES", Integer.toString(requestBytes));
            env.put("LAB_TARGET_MAX_FILE_BYTES", Integer.toString(fileBytes));
            env.put("LAB_TARGET_MAX_DEADLINE_MS", Integer.toString(targetDeadlineMs));
            return new ApplicationsSupervisorTarget(sessionId, epoch, settings, secret, process.start(), file);
        } catch (RuntimeException | IOException ex) {
            Files.deleteIfExists(file);
            throw ex;
        }
    }

    private ApplicationsSupervisorTarget(UUID sessionId, long epoch, JsonNode settings, String secret,
                                         Process process, Path fixtureFile) {
        this.sessionId = sessionId;
        this.epoch = epoch;
        this.settings = settings;
        this.secret = secret;
        this.process = process;
        this.fixtureFile = fixtureFile;
    }

    void awaitStartup(ApplicationsSupervisorHttp http, Instant deadline) throws IOException, InterruptedException {
        try (var output = process.getInputStream()) {
            var line = new StringBuilder();
            for (int i = 0; i < 64; i++) {
                int value = output.read();
                if (value < 0 || value == '\n') break;
                if (value != '\r') line.append((char) value);
            }
            String raw = line.toString();
            if (!raw.matches("applications-v1 [1-9][0-9]{0,4}")) {
                throw new IOException("Учебный JVM не сообщил о запуске");
            }
            port = Integer.parseInt(raw.substring("applications-v1 ".length()));
            credentials = inspect(http, "/_control/credentials", deadline, 4096);
        } finally {
            discardFixture();
        }
    }

    ObjectNode execute(ApplicationsSupervisorHttp http, UUID operationId, JsonNode payload, Instant deadline,
                     int requestBytes, int responseBytes, int fileBytes) throws IOException, InterruptedException {
        if (!process.isAlive() || credentials == null) {
            throw new IllegalArgumentException("Учебная среда недоступна");
        }
        String method = string(payload, "method", 8);
        String path = localPath(string(payload, "path", 480));
        if (!METHODS.contains(method)) throw new IllegalArgumentException("HTTP-метод не входит в учебный профиль");
        var query = new ArrayList<String>();
        for (var pair : pairs(payload.path("query"), 32)) {
            query.add(encode(pair.name()) + "=" + encode(pair.value()));
        }
        String target = path + (query.isEmpty() ? "" : "?" + String.join("&", query));
        if (target.length() > 4096) throw new IllegalArgumentException("Учебный адрес слишком длинный");
        var request = ApplicationsSupervisorHttp.request(port, target);
        String id = operationId.toString();
        String session = sessionId.toString();
        String generation = Long.toString(epoch);
        String end = Long.toString(deadline.toEpochMilli());
        request.header("X-Lab-Operation-Id", id).header("X-Lab-Session-Id", session)
                .header("X-Lab-Epoch", generation).header("X-Lab-Deadline", end)
                .header("X-Lab-Signature", TargetAuth.signature(secret, method, target, id, session, generation, end));
        for (var pair : pairs(payload.path("headers"), 16)) {
            if (!HEADERS.contains(pair.name().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Заголовок не входит в учебный профиль");
            }
            request.header(pair.name(), pair.value());
        }
        setAuth(request, string(payload, "authSource", 20));
        var body = ApplicationsSupervisorTransfer.from(payload.path("body"), method, path, requestBytes, fileBytes);
        if (body.type() != null) request.header("Content-Type", body.type());
        request.method(method, body.stream());

        var response = http.send(request, deadline, responseBytes);
        if (response.headers().firstValue("X-Lab-Context-Failure").isPresent()
                || response.headers().firstValue("Content-Encoding").filter(value -> !value.equalsIgnoreCase("identity")).isPresent()) {
            throw new IOException("Вызов не завершился в границах учебной среды");
        }
        var result = JSON_MAPPER.createObjectNode().put("kind", "rest").put("httpStatus", response.statusCode())
                .put("truncated", false);
        var headers = result.putArray("headers");
        RESPONSE_HEADERS.forEach(name -> response.headers().allValues(name).forEach(value ->
                headers.addObject().put("name", name).put("value", value)));
        String media = TargetRequests.mediaType(response.headers().firstValue("Content-Type").orElse(null));
        var received = result.putObject("body").put("mediaType", media);
        if (response.statusCode() == 200 && (path.startsWith("/attachments/")
                || ApplicationsSupervisorTransfer.OCTETS.equals(media))) {
            ApplicationsSupervisorTransfer.download(result, received, media, response.body(), fileBytes);
        } else if (media.endsWith("json") || media.startsWith("text/") || media.equals("application/xml") || response.body().length == 0) {
            try {
                String text = TargetRequests.utf8(response.body());
                if (path.equals("/token") && response.statusCode() == 200) {
                    // Значение не попадает в журнал/БД; следующий Bearer-запрос берёт тот же токен из памяти рантайма.
                    var token = (ObjectNode) JSON_MAPPER.readTree(text);
                    token.put("access_token", "[скрыт: токен текущей среды]");
                    text = JSON_MAPPER.writeValueAsString(token);
                }
                received.put("text", text);
            } catch (CharacterCodingException ex) {
                throw new IOException("Текст ответа имеет неверную кодировку", ex);
            }
        } else throw new IOException("Неизвестный формат ответа учебной среды");
        return result;
    }

    JsonNode inspect(ApplicationsSupervisorHttp http, String route, Instant deadline, int maxBytes)
            throws IOException, InterruptedException {
        for (int attempt = 0; attempt < 3; attempt++) {
            var request = ApplicationsSupervisorHttp.request(port, route).header("X-Lab-Control", secret).GET();
            var response = http.send(request, deadline, maxBytes);
            if (response.statusCode() == 200) return JSON_MAPPER.readTree(response.body());
            // Последние байты ответа могут прийти раньше, чем handler уберёт отметку активности.
            if (!route.equals("/_control/snapshot") || response.statusCode() != 409) break;
            Thread.sleep(10);
        }
        throw new IOException("Учебная среда не подтвердила чтение состояния");
    }

    /** Пропускает опечатки к API, сохраняя локальный адрес и закрытый служебный контур. */
    private static String localPath(String path) {
        var uri = URI.create(path);
        String decoded = uri.getPath();
        if (!path.startsWith("/") || path.startsWith("//") || uri.isAbsolute() || uri.getRawAuthority() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || decoded == null
                || decoded.startsWith("//") || decoded.contains("\\") || decoded.contains("{") || decoded.contains("}")
                || decoded.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.isWhitespace(c))
                || java.util.Arrays.stream(decoded.split("/", -1)).anyMatch(part -> Set.of(".", "..", "_control").contains(part))) {
            throw new IllegalArgumentException("Ожидается относительный путь учебного API без служебных сегментов");
        }
        // Одна и та же UTF-8 запись используется в HTTP-адресе и подписи операции.
        return uri.toASCIIString();
    }

    long epoch() { return epoch; }

    JsonNode settings() { return settings; }

    boolean alive() { return process.isAlive(); }

    boolean destroy(long waitMs) throws InterruptedException {
        if (process.isAlive()) process.destroyForcibly();
        boolean exited = process.waitFor(waitMs, TimeUnit.MILLISECONDS) && !process.isAlive();
        if (exited) discardFixture();
        return exited;
    }

    private void setAuth(HttpRequest.Builder request, String source) {
        if (source.equals("none")) return;
        if (!source.equals("session.read") && !source.equals("session.write")) {
            throw new IllegalArgumentException("Неизвестный источник учебных credentials");
        }
        String mode = credentials.path("mode").asText();
        switch (mode) {
            case "none" -> { }
            case "bearer" -> request.header("Authorization", "Bearer "
                    + credentials.path(source.equals("session.read") ? "readToken" : "writeToken").asText());
            case "basic" -> {
                String basic = credentials.path("username").asText() + ":" + credentials.path("password").asText();
                request.header("Authorization", "Basic "
                        + Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8)));
            }
            case "api_key" -> request.header("X-API-Key", credentials.path("apiKey").asText());
            default -> throw new IllegalArgumentException("Учебная авторизация недоступна");
        }
    }

    private record Pair(String name, String value) { }

    private static List<Pair> pairs(JsonNode node, int limit) {
        if (node.isMissingNode()) return List.of();
        if (!node.isArray() || node.size() > limit) throw new IllegalArgumentException("Слишком много полей запроса");
        var values = new ArrayList<Pair>();
        for (var item : node) {
            if (!item.path("enabled").isBoolean()) throw new IllegalArgumentException("Ожидается состояние поля");
            if (item.path("enabled").booleanValue()) values.add(new Pair(string(item, "name", 100), string(item, "value", 1024)));
        }
        return values;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String string(JsonNode node, String field, int max) {
        if (node == null || !node.path(field).isTextual() || node.path(field).textValue().length() > max) {
            throw new IllegalArgumentException("Некорректное поле REST");
        }
        return node.path(field).textValue();
    }

    private static String javaExecutable() {
        String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", binary).toString();
    }

    private static String childClasspath() {
        var paths = new LinkedHashSet<String>();
        for (Class<?> type : List.of(ApplicationsTarget.class, ObjectMapper.class, JsonFactory.class, JsonProperty.class)) {
            try {
                paths.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
            } catch (java.net.URISyntaxException ex) {
                throw new IllegalStateException("Невозможно запустить фиксированный учебный класс", ex);
            }
        }
        return String.join(File.pathSeparator, paths);
    }

    private void discardFixture() {
        try {
            Files.deleteIfExists(fixtureFile);
        } catch (IOException ex) {
            fixtureFile.toFile().deleteOnExit();
        }
    }
}
