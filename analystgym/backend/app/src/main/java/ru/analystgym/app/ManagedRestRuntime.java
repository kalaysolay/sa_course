package ru.analystgym.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import ru.analystgym.labs.LabCoordinator;
import ru.analystgym.labs.LabSettings;

/** Владеет отдельным REST supervisor в том же контейнере и loopback-сети, что приложение. */
@Component("restRuntime")
@ConditionalOnProperty(prefix = "labs.control", name = "managed-enabled", havingValue = "true")
public class ManagedRestRuntime implements SmartLifecycle, HealthIndicator, DisposableBean {
    private static final Logger LOG = LoggerFactory.getLogger(ManagedRestRuntime.class);
    private static final long MAX_RETRY_SECONDS = 60;
    private static final long STABLE_NANOS = TimeUnit.MINUTES.toNanos(1);
    /** Практика недоступна, но сайт исправен: общий health остаётся UP, группа practice отвечает 503. */
    private static final Status PRACTICE_DOWN = new Status("PRACTICE_DOWN");
    private final LabCoordinator labs;
    private final LabSettings settings;
    private final String classpath;
    private final String secret;
    private final boolean enabled;
    private final boolean localRecovery;
    private final String databaseUrl;
    private LocalRestRuntimeLock localLock;
    private volatile boolean running;
    private volatile Process process;
    private long epoch;
    private int port;
    private int failures;
    private long startedAt;
    private final ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("rest-runtime-retry").factory());

    public ManagedRestRuntime(LabCoordinator labs, LabSettings settings,
            @Value("${labs.control.runtime-classpath}") String classpath,
            @Value("${labs.control.secret:}") String secret,
            @Value("${labs.enabled:false}") boolean labsEnabled,
            @Value("${labs.rest-enabled:false}") boolean restEnabled,
            @Value("${labs.control.local-enabled:false}") boolean localEnabled,
            @Value("${labs.control.local-recovery-enabled:false}") boolean localRecovery,
            @Value("${spring.datasource.url}") String databaseUrl) {
        this.labs = labs;
        this.settings = settings;
        this.classpath = classpath;
        this.secret = secret;
        this.enabled = labsEnabled && restEnabled && localEnabled;
        this.localRecovery = localRecovery;
        this.databaseUrl = databaseUrl;
    }

    /**
     * HTTP-сервер уже слушает порт: supervisor может начать heartbeat без гонки запуска.
     * Ошибка настройки видна при выкладке и останавливает запуск. Остальные сбои касаются только практики.
     */
    @EventListener
    public synchronized void ready(ApplicationReadyEvent event) {
        if (process != null) return;
        if (!enabled || secret.length() < 32) {
            throw new IllegalStateException("Управляемому REST нужны LABS_ENABLED, LABS_REST_ENABLED, LABS_CONTROL_LOCAL_ENABLED и отдельный секрет");
        }
        var directory = Path.of(classpath.endsWith("/*") || classpath.endsWith("\\*")
                ? classpath.substring(0, classpath.length() - 2) : classpath);
        if (!Files.isDirectory(directory)) throw new IllegalStateException("Не установлены библиотеки REST-рантайма");
        port = ((ServletWebServerApplicationContext) event.getApplicationContext()).getWebServer().getPort();
        launch();
    }

    /** Сайт работает независимо от исхода: неудачный запуск практики повторяется с растущей паузой. */
    private synchronized void launch() {
        if (!running || process != null) return;
        try {
            epoch = prepareEpoch();
            process = startSupervisor();
            startedAt = System.nanoTime();
            LOG.info("REST supervisor запущен, поколение {}", epoch);
            var current = process;
            current.onExit().thenRun(() -> retries.execute(() -> lost(current)));
        } catch (IOException | RuntimeException error) {
            releaseLocalLock();
            LOG.warn("Практика REST пока недоступна, сайт работает: {}", error.getMessage());
            retryLater();
        }
    }

    private Process startSupervisor() throws IOException {
        String executable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        var builder = new ProcessBuilder(executable, "-Xmx96m", "-cp", classpath,
                "ru.analystgym.labs.runtime.ApplicationsSupervisor").inheritIO();
        var environment = builder.environment();
        // БД, JWT и ключи провайдеров не нужны дочернему процессу надзора.
        environment.keySet().removeIf(name -> !List.of("SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "PATH")
                .contains(name.toUpperCase(java.util.Locale.ROOT)) && !name.startsWith("LAB_REST_"));
        environment.put("LABS_CONTROL_PORT", Integer.toString(port));
        environment.put("LABS_CONTROL_SECRET", secret);
        environment.put("LAB_REST_RESOURCE_EPOCH", Long.toString(epoch));
        // Одно место сверх учебных остаётся запасом на смену среды.
        environment.putIfAbsent("LAB_REST_LOCAL_MAX_WORKSPACES",
                Integer.toString(settings.admission().restLearningWorkspaces() + 1));
        return builder.start();
    }

    /** Supervisor завершился сам. Его среды завершаются следом, новое поколение проверит это перед стартом. */
    private synchronized void lost(Process exited) {
        if (!running || process != exited) return;
        LOG.error("REST supervisor неожиданно завершился с кодом {}; практика перезапускается, сайт работает",
                exited.exitValue());
        process = null;
        releaseLocalLock();
        if (System.nanoTime() - startedAt > STABLE_NANOS) failures = 0;
        retryLater();
    }

    private void retryLater() {
        long delay = Math.min(MAX_RETRY_SECONDS, 1L << Math.min(failures++, 6));
        retries.schedule(this::launch, delay, TimeUnit.SECONDS);
    }

    /**
     * Старое поколение закрывается только после проверки, что его процессов здесь нет, а heartbeat устарел.
     * Чужой живой supervisor так не вытесняется: его свежий heartbeat отменяет восстановление.
     */
    private long prepareEpoch() throws IOException {
        if (localRecovery) {
            localLock = LocalRestRuntimeLock.acquire(databaseUrl);
            LocalRestRuntimeLock.requireStopped();
        }
        var resource = labs.resourceStatus(LabSettings.Kind.REST);
        try { return labs.managedRestEpoch(); }
        catch (IllegalStateException error) {
            if (!localRecovery) LocalRestRuntimeLock.requireStopped();
            long next = labs.recoverManagedRest(resource.epoch());
            LOG.info("Подтверждена остановка старого REST-рантайма; новое поколение {}", next);
            return next;
        }
    }

    private void releaseLocalLock() {
        var current = localLock;
        localLock = null;
        if (current != null) {
            try { current.close(); }
            catch (IOException error) { LOG.warn("Не удалось освободить локальную блокировку REST", error); }
        }
    }

    @Override
    public void start() { running = true; }

    @Override
    public boolean isRunning() { return running; }

    // Останавливаем дочерние среды раньше HTTP-сервера и источника данных.
    @Override
    public int getPhase() { return Integer.MAX_VALUE; }

    /** Подтверждение остановки выдаётся только после фактического завершения всех дочерних процессов. */
    @Override
    public synchronized void stop() {
        running = false;
        var current = process;
        if (current == null) { releaseLocalLock(); return; }
        boolean wasAlive = current.isAlive();
        boolean idle = labs.quiesceManagedRest(epoch);
        var children = current.descendants().toList();
        try {
            current.destroy();
            if (!current.waitFor(8, TimeUnit.SECONDS)) current.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
            for (var child : children) if (child.isAlive()) child.destroyForcibly();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (children.stream().anyMatch(ProcessHandle::isAlive) && System.nanoTime() < until) Thread.sleep(50);
            if (current.isAlive() || children.stream().anyMatch(ProcessHandle::isAlive)) {
                labs.invalidate(LabSettings.Kind.REST, epoch);
                LOG.error("Остановка REST не подтверждена; ресурс закрыт");
                return;
            }
            // Supervisor обычно сменил epoch сам. Если control API уже недоступен, завершаем это через координатор.
            var status = labs.resourceStatus(LabSettings.Kind.REST);
            if (status.epoch() == epoch && wasAlive && idle && labs.invalidate(LabSettings.Kind.REST, epoch)) {
                labs.confirmResourceStopped(LabSettings.Kind.REST, epoch);
            }
            LOG.info("REST supervisor и дочерние среды остановлены");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            labs.invalidate(LabSettings.Kind.REST, epoch);
        } finally {
            process = null;
            releaseLocalLock();
        }
    }

    @Override
    public void destroy() { retries.shutdownNow(); }

    /** Здоровье включает фактический heartbeat, а не только наличие Java-процесса. */
    @Override
    public Health health() {
        var current = process;
        if (!running || current == null || !current.isAlive()) return Health.status(PRACTICE_DOWN).build();
        var status = labs.resourceStatus(LabSettings.Kind.REST);
        return status.epoch() == epoch && status.fresh() ? Health.up().build() : Health.status(PRACTICE_DOWN).build();
    }
}
