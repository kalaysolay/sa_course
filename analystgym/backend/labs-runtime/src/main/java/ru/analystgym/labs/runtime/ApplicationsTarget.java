package ru.analystgym.labs.runtime;

import static ru.analystgym.labs.runtime.TargetRequests.JSON;
import static ru.analystgym.labs.runtime.TargetRequests.JSON_MAPPER;
import static ru.analystgym.labs.runtime.TargetRequests.MERGE_PATCH;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Управляемый учебный HTTP API applications@1 в отдельном процессе среды. */
public final class ApplicationsTarget implements AutoCloseable {
    private final HttpServer server;
    private final ThreadPoolExecutor workers;
    private final ScheduledThreadPoolExecutor deadlines;
    private final TargetAuth auth;
    private final ApplicationsState state;
    private final Limits limits;
    private final Set<UUID> seen = new HashSet<>();
    private final Map<UUID, Active> active = new ConcurrentHashMap<>();

    /** Пределы закрепляются при запуске процесса. */
    public record Limits(int requestBytes, int headers, int headerChars, int queryParameters, int rows,
                         int records, long maxDeadlineMs, int maxFileBytes, int maxUploadBytes,
                         long attachmentBytes, int attachmentCount) {
        public Limits {
            if (requestBytes < 1 || requestBytes > 16_777_216 || headers < 8 || headerChars < 256
                    || queryParameters < 1 || rows < 1 || rows > 2000 || records < 1 || maxDeadlineMs < 1
                    || maxDeadlineMs > 60000 || maxFileBytes < 1 || maxUploadBytes <= maxFileBytes
                    || maxUploadBytes > 16_777_216 || attachmentBytes < maxFileBytes || attachmentCount < 1) {
                throw new IllegalArgumentException("Некорректные пределы applications@1");
            }
        }
    }

    /** Точка входа процессов локального стенда. */
    public static void main(String[] args) throws IOException {
        // Среда не переживает свой supervisor: иначе после его сбоя она занимала бы память и мешала перезапуску.
        ProcessHandle.current().parent().ifPresent(parent -> parent.onExit()
                .thenRun(() -> Runtime.getRuntime().halt(0)));
        var env = System.getenv();
        int port = Integer.parseInt(env.getOrDefault("LAB_TARGET_PORT", "0"));
        UUID session = UUID.fromString(env.get("LAB_TARGET_SESSION_ID"));
        int epoch = Integer.parseInt(env.getOrDefault("LAB_TARGET_EPOCH", "1"));
        String mode = env.getOrDefault("LAB_TARGET_AUTH", "none");
        String secret = env.get("LAB_TARGET_CONTROL_SECRET");
        JsonNode fixture = null;
        String file = env.get("LAB_TARGET_FIXTURE_FILE");
        if (file != null) {
            try (var input = Files.newInputStream(Path.of(file))) {
                byte[] bytes = input.readNBytes(1_048_577);
                if (bytes.length > 1_048_576) throw new IllegalArgumentException("Фикстура слишком велика");
                fixture = TargetRequests.json(bytes);
            }
        }
        var limits = new Limits(
                Integer.parseInt(env.getOrDefault("LAB_TARGET_REQUEST_BYTES", "131072")),
                Integer.parseInt(env.getOrDefault("LAB_TARGET_MAX_HEADERS", "32")),
                Integer.parseInt(env.getOrDefault("LAB_TARGET_MAX_HEADER_CHARS", "16384")),
                Integer.parseInt(env.getOrDefault("LAB_TARGET_MAX_QUERY_PARAMS", "32")),
                Integer.parseInt(env.getOrDefault("LAB_TARGET_MAX_ROWS", "1000")),
                Integer.parseInt(env.getOrDefault("LAB_TARGET_MAX_RECORDS", "1000")),
                Long.parseLong(env.getOrDefault("LAB_TARGET_MAX_DEADLINE_MS", "10000")),
                Integer.parseInt(env.getOrDefault("LAB_TARGET_MAX_FILE_BYTES", "2097152")),
                Integer.parseInt(env.getOrDefault("LAB_TARGET_MAX_UPLOAD_BYTES", "4194304")),
                Long.parseLong(env.getOrDefault("LAB_TARGET_MAX_ATTACHMENT_BYTES", "8388608")),
                Integer.parseInt(env.getOrDefault("LAB_TARGET_MAX_ATTACHMENTS", "64")));
        var target = new ApplicationsTarget(port, session, epoch, mode, secret, limits, fixture);
        Runtime.getRuntime().addShutdownHook(new Thread(target::close, "applications-stop"));
        System.out.println("applications-v1 " + target.port());
    }

    /** Стартует на loopback, оставляя provision/destroy внешнему процессу. */
    public ApplicationsTarget(int port, UUID session, int epoch, String mode, String controlSecret, Limits limits,
                              JsonNode fixture) throws IOException {
        if (session == null || epoch < 1 || controlSecret == null || controlSecret.length() < 32
                || !Set.of("none", "basic", "bearer", "api_key").contains(mode)) {
            throw new IllegalArgumentException("Не настроен контекст учебного HTTP-стенда");
        }
        this.limits = limits;
        this.auth = new TargetAuth(session, epoch, controlSecret, limits.maxDeadlineMs(), mode);
        this.state = new ApplicationsState(limits.rows(), limits.records(), fixture);
        this.workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));
        this.deadlines = new ScheduledThreadPoolExecutor(1);
        this.deadlines.setRemoveOnCancelPolicy(true);
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8);
        server.setExecutor(workers);
        server.createContext("/", this::handle);
        server.start();
    }

    /** Фактический локальный порт. */
    public int port() { return server.getAddress().getPort(); }

    /** Закрывает обработчики, сокеты и timers этой среды. */
    @Override
    public void close() {
        server.stop(0);
        deadlines.shutdownNow();
        workers.shutdownNow();
    }

    private void handle(HttpExchange exchange) {
        UUID id = null;
        try {
            TargetRequests.requireHeaders(exchange, limits.headers(), limits.headerChars());
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getRawPath();
            if (path.startsWith("/_control/")) {
                control(exchange, method, path);
                return;
            }
            var operation = auth.operation(exchange.getRequestHeaders(), method, exchange.getRequestURI().toASCIIString());
            reserve(operation.id());
            id = operation.id();
            var running = new Active(exchange, operation);
            active.put(id, running);
            var deadline = deadlines.schedule(running::cancel,
                    Math.max(0, operation.deadline() - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            try {
                exchange.getResponseHeaders().set("X-Request-Id", id.toString());
                if (!knownPath(path)) throw TargetProblem.missing();
                // /token аутентифицирует учебного клиента собственной формой; подпись операции обязательна и здесь.
                if (!path.equals("/token")) {
                    auth.verifyTraining(exchange.getRequestHeaders(), !method.equals("GET") && !path.equals("/echo"));
                }
                route(exchange, method, path, operation);
            } finally {
                deadline.cancel(false);
            }
        } catch (TargetProblem error) {
            try {
                if (error.authenticate != null) exchange.getResponseHeaders().set("WWW-Authenticate", error.authenticate);
                if (error.internal) exchange.getResponseHeaders().set("X-Lab-Context-Failure", error.code);
                respond(exchange, error.status, Map.of("code", error.code, "message", error.getMessage(), "fieldErrors", error.fields));
            } catch (IOException ignored) {
                // Истёк deadline или исполнитель завершил соединение.
            }
        } catch (IOException ignored) {
            // Состояние по операции выясняется отдельным inspect.
        } finally {
            exchange.close();
            if (id != null) active.remove(id);
        }
    }

    private synchronized void reserve(UUID id) {
        if (seen.contains(id)) throw TargetProblem.context(409, "duplicate_operation");
        if (seen.size() >= limits.records()) throw TargetProblem.context(429, "context_record_limit");
        seen.add(id);
    }

    private void control(HttpExchange exchange, String method, String path) throws IOException {
        if (!auth.control(exchange.getRequestHeaders())) throw TargetProblem.missing();
        if (method.equals("GET") && path.equals("/_control/credentials")) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            respond(exchange, 200, auth.credentials());
        } else if (method.equals("GET") && path.equals("/_control/snapshot")) {
            if (!active.isEmpty()) throw TargetProblem.context(409, "operation_running");
            respond(exchange, 200, state.snapshot());
        } else if (method.equals("GET") && path.equals("/_control/inspect")) {
            respond(exchange, 200, Map.of("activeOperationIds", active.keySet()));
        } else if (method.equals("POST") && path.startsWith("/_control/cancel/")) {
            UUID operation;
            try {
                operation = UUID.fromString(path.substring("/_control/cancel/".length()));
            } catch (IllegalArgumentException ex) {
                throw TargetProblem.missing();
            }
            var running = active.get(operation);
            if (running != null) running.cancel();
            respond(exchange, 202, Map.of("state", running == null ? "inactive" : "stop_requested"));
        } else throw TargetProblem.missing();
    }

    private void route(HttpExchange exchange, String method, String path, TargetAuth.Operation operation) throws IOException {
        if (path.equals("/token")) {
            token(exchange, method, operation);
            return;
        }
        if (path.equals("/echo")) {
            echo(exchange, method, operation);
            return;
        }
        if (path.startsWith("/attachments/")) {
            if (!method.equals("GET")) throw method(exchange, "GET");
            var file = state.attachment(TargetRequests.pathId(path.substring("/attachments/".length())));
            TargetRequests.accept(exchange, file.meta().mediaType());
            exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"attachment-" + file.meta().id() + "\"");
            send(exchange, 200, file.meta().mediaType(), file.bytes());
            return;
        }
        if (path.equals("/applications")) {
            if (method.equals("GET")) {
                TargetRequests.accept(exchange, JSON);
                respond(exchange, 200, state.list(TargetRequests.collectionQuery(exchange.getRequestURI().getRawQuery(), limits.queryParameters())));
                return;
            }
            if (method.equals("POST")) {
                TargetRequests.accept(exchange, JSON);
                var result = state.create(operation, TargetAuth.single(exchange.getRequestHeaders(), "Idempotency-Key"),
                        body(exchange, operation, JSON));
                exchange.getResponseHeaders().set("Location", "/applications/" + result.id());
                respond(exchange, 201, result);
                return;
            }
            throw method(exchange, "GET, POST");
        }
        if (!path.startsWith("/applications/")) throw TargetProblem.missing();
        String[] parts = path.substring("/applications/".length()).split("/", -1);
        if (parts.length > 2 || (parts.length == 2 && !Set.of("submit", "attachments").contains(parts[1]))) throw TargetProblem.missing();
        int id = TargetRequests.pathId(parts[0]);
        if (parts.length == 2) {
            if (!method.equals("POST")) throw method(exchange, "POST");
            TargetRequests.accept(exchange, JSON);
            if (parts[1].equals("attachments")) {
                var upload = TargetMultipart.read(exchange, operation, limits.maxFileBytes(), limits.maxUploadBytes());
                var file = state.attach(operation, id, upload, limits.attachmentBytes(), limits.attachmentCount());
                exchange.getResponseHeaders().set("Location", "/attachments/" + file.id());
                respond(exchange, 201, file);
                return;
            }
            if (TargetRequests.body(exchange, limits.requestBytes(), operation).length != 0) {
                throw new TargetProblem(400, "unexpected_body", "Это действие не принимает тело");
            }
            respond(exchange, 200, state.submit(operation, id));
            return;
        }
        switch (method) {
            case "GET" -> {
                TargetRequests.accept(exchange, JSON);
                respond(exchange, 200, state.get(id));
            }
            case "PUT", "PATCH" -> {
                TargetRequests.accept(exchange, JSON);
                respond(exchange, 200, state.update(operation, id,
                        body(exchange, operation, method.equals("PUT") ? JSON : MERGE_PATCH), method));
            }
            case "DELETE" -> {
                state.delete(operation, id);
                exchange.sendResponseHeaders(204, -1);
            }
            default -> throw method(exchange, "GET, PUT, PATCH, DELETE");
        }
    }

    /** Неизвестный адрес возвращает 404 до проверки учебного Bearer, но после подписи операции. */
    private static boolean knownPath(String path) {
        return Set.of("/token", "/echo", "/applications").contains(path)
                || path.matches("/attachments/[A-Za-z0-9%._~-]{1,150}")
                || path.matches("/applications/[A-Za-z0-9%._~-]{1,150}(/(submit|attachments))?");
    }

    private void token(HttpExchange exchange, String method, TargetAuth.Operation operation) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("Pragma", "no-cache");
        if (!method.equals("POST")) throw method(exchange, "POST");
        TargetRequests.accept(exchange, JSON);
        String media = TargetRequests.mediaType(TargetAuth.single(exchange.getRequestHeaders(), "Content-Type"));
        TargetRequests.requireMediaType(exchange, media.equals(JSON) ? JSON : "application/x-www-form-urlencoded");
        try {
            if (exchange.getRequestHeaders().containsKey("Authorization")) {
                throw new TargetProblem(400, "invalid_request", "Учебный /token принимает реквизиты клиента в теле, без Bearer");
            }
            byte[] bytes = TargetRequests.body(exchange, Math.min(limits.requestBytes(), 4096), operation);
            var form = media.equals(JSON) ? TargetRequests.tokenJson(bytes) : TargetRequests.tokenForm(bytes);
            respond(exchange, 200, auth.token(form));
        } catch (TargetProblem error) {
            if (error.status != 400) throw error;
            respond(exchange, 400, Map.of("error", error.code, "error_description", error.getMessage()));
        }
    }

    private void echo(HttpExchange exchange, String method, TargetAuth.Operation operation) throws IOException {
        if (!method.equals("POST")) throw method(exchange, "POST");
        String media = TargetRequests.mediaType(TargetAuth.single(exchange.getRequestHeaders(), "Content-Type"));
        if (!Set.of("text/plain", "application/xml", "application/octet-stream").contains(media)) {
            throw new TargetProblem(415, "unsupported_media_type", "Формат тела эха не поддерживается");
        }
        TargetRequests.accept(exchange, media);
        var bytes = TargetRequests.body(exchange, limits.requestBytes(), operation);
        exchange.getResponseHeaders().set("Content-Disposition", "attachment");
        send(exchange, 200, media, bytes);
    }

    private JsonNode body(HttpExchange exchange, TargetAuth.Operation operation, String expected) throws IOException {
        TargetRequests.requireMediaType(exchange, expected);
        return TargetRequests.json(TargetRequests.body(exchange, limits.requestBytes(), operation));
    }

    private static TargetProblem method(HttpExchange exchange, String allowed) {
        exchange.getResponseHeaders().set("Allow", allowed);
        return new TargetProblem(405, "method_not_allowed", "Метод не поддерживается для этого ресурса");
    }

    private static void respond(HttpExchange exchange, int status, Object value) throws IOException {
        send(exchange, status, JSON, JSON_MAPPER.writeValueAsBytes(value));
    }

    private static void send(HttpExchange exchange, int status, String media, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", media);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) exchange.getResponseBody().write(bytes);
    }

    private record Active(HttpExchange exchange, TargetAuth.Operation operation) {
        void cancel() {
            operation.cancelled().set(true);
            exchange.close();
        }
    }
}
