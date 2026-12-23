package ru.analystgym.labs.runtime;

import static ru.analystgym.labs.runtime.TargetRequests.JSON_MAPPER;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Локальный REST supervisor. Контролирует дочерние JVM отдельно от выполнения HTTP. */
public final class ApplicationsSupervisor implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(ApplicationsSupervisor.class.getName());
    private static final long DESTROY_WAIT_MS = 150;
    private static final long STOP_RECONCILE_GRACE_MS = 5000;
    private final Settings settings;
    private final ApplicationsSupervisorHttp appHttp = new ApplicationsSupervisorHttp();
    private final ApplicationsSupervisorHttp targetHttp = new ApplicationsSupervisorHttp();
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1);
    private final ConcurrentHashMap<UUID, ApplicationsSupervisorTarget> workspaces = new ConcurrentHashMap<>();
    private final AtomicReference<Work> running = new AtomicReference<>();
    private final AtomicBoolean closing = new AtomicBoolean();
    private volatile boolean ownedEpoch;

    /** Конфигурация локального запуска из доверенного окружения. */
    public record Settings(int controlPort, String controlSecret, long resourceEpoch, int pollMs, int controlTimeoutMs,
                           int heapMb, int maxWorkspaces, int requestBytes, int responseBytes, int fileBytes, int targetDeadlineMs) {
        public Settings {
            if (controlPort < 1 || controlPort > 65535 || controlSecret == null || controlSecret.length() < 32
                    || resourceEpoch < 1 || pollMs < 20 || pollMs > 500 || controlTimeoutMs < 100 || controlTimeoutMs > 1000
                    || heapMb < 16 || heapMb > 128 || maxWorkspaces < 1 || maxWorkspaces > 16
                    || requestBytes < 1 || requestBytes > 131072 || responseBytes < 1 || responseBytes > 1048576
                    || fileBytes < 1 || fileBytes > 786432 || fileBytes > responseBytes
                    || targetDeadlineMs < 1 || targetDeadlineMs > 60000) {
                throw new IllegalArgumentException("Некорректный локальный профиль REST supervisor");
            }
        }
    }

    /** Запускает локальный надзор с отдельным секретом и портом control plane. */
    public static void main(String[] args) throws InterruptedException {
        HttpDefaults.configure();
        var env = System.getenv();
        var settings = new Settings(
                Integer.parseInt(env.getOrDefault("LABS_CONTROL_PORT", "8080")), env.get("LABS_CONTROL_SECRET"),
                Long.parseLong(env.getOrDefault("LAB_REST_RESOURCE_EPOCH", "1")),
                Integer.parseInt(env.getOrDefault("LAB_REST_CONTROL_POLL_MS", "200")),
                Integer.parseInt(env.getOrDefault("LAB_REST_CONTROL_TIMEOUT_MS", "500")),
                Integer.parseInt(env.getOrDefault("LAB_REST_TARGET_HEAP_MB", "48")),
                Integer.parseInt(env.getOrDefault("LAB_REST_LOCAL_MAX_WORKSPACES", "5")),
                Integer.parseInt(env.getOrDefault("LAB_REST_MAX_REQUEST_BYTES", "131072")),
                Integer.parseInt(env.getOrDefault("LAB_REST_MAX_RESPONSE_BYTES", "1048576")),
                Integer.parseInt(env.getOrDefault("LAB_REST_GATEWAY_MAX_FILE_BYTES", "786432")),
                Integer.parseInt(env.getOrDefault("LAB_REST_EXECUTION_TIMEOUT_MS", "10000")));
        try (var service = new ApplicationsSupervisor(settings)) {
            Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().unstarted(service::close));
            service.run();
        }
    }

    /** Подключает выделенный HTTP transport для control и учебных операций. */
    public ApplicationsSupervisor(Settings settings) {
        this.settings = settings;
        deadlines.setRemoveOnCancelPolicy(true);
    }

    /** Блокирующий цикл надзора. Работа задания выполняется в отдельном потоке. */
    public void run() throws InterruptedException {
        long lastControl = System.nanoTime();
        while (!closing.get()) {
            var current = running.get();
            if (current != null && !current.deadline.isAfter(Instant.now())) {
                stop(current);
            }
            try {
                if (!accepted(call("/heartbeat", JSON_MAPPER.createObjectNode()
                        .put("resourceEpoch", settings.resourceEpoch()).put("online", true)))) {
                    return;
                }
                ownedEpoch = true;
                var stops = call(epochRoute("/stops"), null);
                if (stops == null || !stops.isArray()) throw new IOException("Некорректный список остановок");
                for (var requested : stops) {
                    acknowledgeStop(requested);
                }
                observeWork();
                lastControl = System.nanoTime();
            } catch (IOException ex) {
                // После обрыва не принимаем новое исполнение на неизвестном поколении.
                if (ownedEpoch && System.nanoTime() - lastControl > Duration.ofSeconds(2).toNanos()) {
                    LOG.log(System.Logger.Level.WARNING, "Потерян локальный канал REST supervisor");
                    return;
                }
            }
            Thread.sleep(settings.pollMs());
        }
    }

    private void observeWork() throws IOException, InterruptedException {
        var current = running.get();
        if (current == null) {
            var lease = call(epochRoute("/claim"), null);
            if (lease != null && !closing.get()) {
                var work = new Work(lease, settings.resourceEpoch());
                var thread = Thread.ofPlatform().name("applications-worker").unstarted(() -> execute(work));
                work.thread = thread;
                running.set(work);
                long delay = Math.max(0, Duration.between(Instant.now(), work.deadline).toMillis());
                work.deadlineTask = deadlines.schedule(() -> {
                    if (running.get() != work) return;
                    try {
                        stop(work);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }, delay, TimeUnit.MILLISECONDS);
                thread.start();
            }
        } else if (!current.stopping.get() && !current.finishing && !accepted(call("/renew", current.lease))) {
            if (running.get() == current && !current.finishing) stop(current);
        } else if (current.stopping.get()
                && current.deadline.plusMillis(STOP_RECONCILE_GRACE_MS).isBefore(Instant.now())) {
            // Нет подтверждённого terminal outcome. Не продолжаем на этом поколении.
            throw new IOException("Исход остановки REST неизвестен");
        }
    }

    private void execute(Work work) {
        try {
            var result = switch (work.action) {
                case "provision" -> provision(work, false);
                case "reset" -> provision(work, true);
                case "close", "expire" -> closeWorkspace(work);
                case "execute" -> launchRequest(work);
                case "check" -> snapshot(work);
                case "rest_preflight" -> ApplicationsSupervisorRehearsal.run(requireWorkspace(work), targetHttp,
                        work.lease.path("payload"), settings, work.deadline, () -> requireActive(work));
                default -> throw new IllegalArgumentException("Действие ещё не поддержано локальным supervisor");
            };
            finish(work, true, result);
        } catch (IllegalArgumentException ex) {
            try {
                finish(work, false, JSON_MAPPER.createObjectNode().put("kind", "runtime_error")
                        .put("code", "invalid_runtime_command"));
            } catch (IOException ignored) {
                work.stopping.set(true);
            } catch (InterruptedException interrupted) {
                work.stopping.set(true);
                Thread.currentThread().interrupt();
            }
        } catch (IOException ex) {
            // Команда могла изменить состояние до обрыва. Не отправляем ложный terminal Check.
            work.stopping.set(true);
        } catch (InterruptedException ex) {
            work.stopping.set(true);
            Thread.currentThread().interrupt();
        } finally {
            work.done = true;
        }
    }

    private JsonNode provision(Work work, boolean reset) throws IOException, InterruptedException {
        var old = workspaces.get(work.sessionId);
        JsonNode config = work.lease.path("payload");
        if (reset) {
            // После перезапуска supervisor прежней среды здесь нет: поднимаем её заново из сохранённых данных.
            boolean lost = old == null;
            if (lost ? config.isMissingNode() || config.isNull() || workspaces.size() >= settings.maxWorkspaces()
                    : old.epoch() != work.epoch) {
                throw new IllegalArgumentException("Нет локальной среды, которую можно сбросить");
            }
            if (!lost) {
                work.target = old;
                if (!old.destroy(DESTROY_WAIT_MS)) throw new IOException("Старая среда не остановлена");
                if (config.isMissingNode() || config.isNull()) config = old.settings();
            }
        } else if (old != null || workspaces.size() >= settings.maxWorkspaces()) {
            throw new IllegalArgumentException("Нет места для новой локальной среды");
        }
        requireActive(work);
        long newEpoch = reset ? Math.addExact(work.epoch, 1) : work.epoch;
        var target = ApplicationsSupervisorTarget.start(work.sessionId, newEpoch, config, settings.heapMb(),
                settings.requestBytes(), settings.fileBytes(), settings.targetDeadlineMs());
        work.target = target;
        workspaces.put(work.sessionId, target);
        requireActive(work);
        target.awaitStartup(targetHttp, work.deadline);
        return JSON_MAPPER.createObjectNode().put("kind", "workspace").put("epoch", newEpoch);
    }

    private JsonNode closeWorkspace(Work work) throws IOException, InterruptedException {
        var workspace = requireWorkspace(work);
        if (!workspace.destroy(DESTROY_WAIT_MS)) throw new IOException("Локальная среда ещё останавливается");
        return JSON_MAPPER.createObjectNode().put("kind", "workspace").put("state", "stopped");
    }

    private JsonNode launchRequest(Work work) throws IOException, InterruptedException {
        var workspace = requireWorkspace(work);
        requireActive(work);
        return workspace.execute(targetHttp, work.id, work.lease.path("payload"), work.deadline,
                settings.requestBytes(), settings.responseBytes(), settings.fileBytes());
    }

    private JsonNode snapshot(Work work) throws IOException, InterruptedException {
        var workspace = requireWorkspace(work);
        requireActive(work);
        return JSON_MAPPER.createObjectNode().put("kind", "rest_snapshot")
                .set("state", workspace.inspect(targetHttp, "/_control/snapshot", work.deadline, settings.responseBytes()));
    }

    private ApplicationsSupervisorTarget requireWorkspace(Work work) {
        var workspace = workspaces.get(work.sessionId);
        if (workspace == null || workspace.epoch() != work.epoch) {
            throw new IllegalArgumentException("Локальная среда не принадлежит этой задаче");
        }
        work.target = workspace;
        return workspace;
    }

    private void finish(Work work, boolean success, JsonNode result) throws IOException, InterruptedException {
        requireActive(work);
        var request = JSON_MAPPER.createObjectNode().put("success", success);
        request.set("lease", work.lease);
        request.set("result", result);
        work.finishing = true;
        if (!accepted(call("/finish", request))) {
            work.stopping.set(true);
            return;
        }
        if (success && (work.action.equals("close") || work.action.equals("expire"))) {
            workspaces.remove(work.sessionId, work.target);
        }
        running.compareAndSet(work, null);
        work.deadlineTask.cancel(false);
    }

    private void acknowledgeStop(JsonNode requested) throws IOException, InterruptedException {
        var work = running.get();
        if (work == null || !work.matches(requested)) return;
        if (stop(work) && accepted(call("/stopped", requested))) {
            running.compareAndSet(work, null);
            work.deadlineTask.cancel(false);
        }
    }

    private static boolean stop(Work work) throws InterruptedException {
        if (work.stopping.compareAndSet(false, true) && work.thread != null) work.thread.interrupt();
        var target = work.target;
        boolean exited = target == null || target.destroy(DESTROY_WAIT_MS);
        // Пока worker может запустить дочерний JVM, отсутствие процесса ничего не подтверждает.
        return exited && work.done && target == work.target;
    }

    private void requireActive(Work work) throws IOException {
        if (closing.get() || work.stopping.get() || !work.deadline.isAfter(Instant.now())) {
            throw new IOException("Истёк допуск к учебной операции");
        }
    }

    private JsonNode call(String route, JsonNode payload) throws IOException, InterruptedException {
        String path = "/internal/labs/REST" + route;
        var builder = ApplicationsSupervisorHttp.request(settings.controlPort(), path)
                .header("Authorization", "Bearer " + settings.controlSecret());
        var body = payload == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(JSON_MAPPER.writeValueAsBytes(payload));
        if (payload != null) builder.header("Content-Type", "application/json");
        var response = appHttp.send(builder.POST(body), Instant.now().plusMillis(settings.controlTimeoutMs()), 4_194_304);
        if (response.statusCode() == 204) return null;
        if (response.statusCode() != 200) throw new IOException("Недоступен локальный control API");
        return JSON_MAPPER.readTree(response.body());
    }

    private String epochRoute(String route) {
        return route + "?resourceEpoch=" + settings.resourceEpoch();
    }

    private static boolean accepted(JsonNode body) {
        return body != null && body.path("accepted").booleanValue();
    }

    /** Закрывает admission и подтверждает смену поколения только после завершения известных процессов. */
    @Override
    public void close() {
        if (!closing.compareAndSet(false, true)) return;
        boolean invalidated = false;
        try {
            if (ownedEpoch) {
                invalidated = accepted(call(epochRoute("/invalidate"), null));
            }
        } catch (IOException ignored) {
            // Доступность управляющего API не является условием локальной остановки.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        boolean ended = true;
        var work = running.get();
        if (work != null) {
            work.stopping.set(true);
            work.thread.interrupt();
            ended = destroyForShutdown(work.target);
            try {
                work.thread.join(2000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            ended = destroyForShutdown(work.target) && work.done && ended;
        }
        for (var target : workspaces.values()) {
            ended = destroyForShutdown(target) && ended;
        }
        try {
            if (invalidated && ended) {
                var result = call(epochRoute("/resource-stopped"), null);
                LOG.log(System.Logger.Level.INFO, "REST supervisor завершён, следующее поколение {0}",
                        result == null ? "не подтверждено" : result.path("resourceEpoch").asText());
            }
        } catch (IOException ignored) {
            // Неподтверждённое поколение остаётся закрытым.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            deadlines.shutdownNow();
            appHttp.close();
            targetHttp.close();
        }
    }

    private static boolean destroyForShutdown(ApplicationsSupervisorTarget target) {
        if (target == null) return true;
        try {
            return target.destroy(500);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static final class Work {
        private final JsonNode lease;
        private final UUID id;
        private final UUID sessionId;
        private final long epoch;
        private final Instant deadline;
        private final String action;
        private final AtomicBoolean stopping = new AtomicBoolean();
        private volatile ApplicationsSupervisorTarget target;
        private volatile boolean done;
        private volatile boolean finishing;
        private ScheduledFuture<?> deadlineTask;
        private Thread thread;

        Work(JsonNode lease, long resourceEpoch) throws IOException {
            this.lease = lease;
            try {
                id = UUID.fromString(lease.path("id").asText());
                sessionId = UUID.fromString(lease.path("sessionId").asText());
                epoch = lease.path("epoch").asLong();
                deadline = Instant.parse(lease.path("executionDeadline").asText());
                action = lease.path("action").asText();
                if (epoch < 1 || lease.path("resourceEpoch").asLong() != resourceEpoch
                        || !"rest".equals(lease.path("kind").asText())) {
                    throw new IllegalArgumentException("Чужой контекст задачи");
                }
            } catch (RuntimeException ex) {
                throw new IOException("Некорректный REST lease", ex);
            }
        }

        boolean matches(JsonNode stop) {
            return id.toString().equals(stop.path("operationId").asText())
                    && sessionId.toString().equals(stop.path("sessionId").asText())
                    && epoch == stop.path("epoch").asLong()
                    && lease.path("resourceEpoch").equals(stop.path("resourceEpoch"))
                    && Objects.equals(lease.path("leaseId"), stop.path("leaseId"));
        }
    }

    private static final class HttpDefaults {
        private static void configure() {
            System.setProperty("jdk.httpclient.disableRetryConnect", "true");
            System.setProperty("jdk.httpclient.enableAllMethodRetry", "false");
            System.setProperty("jdk.httpclient.redirects.retrylimit", "1");
            System.setProperty("jdk.http.maxHeaderSize", "32768");
        }
    }
}
