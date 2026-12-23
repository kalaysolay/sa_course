package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Настоящие рестарты app/supervisor/учебной JVM на отдельной БД без ручного исправления флагов. */
@Testcontainers
class ManagedRestRuntimeRecoveryIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");
    @TempDir Path directory;
    private final List<Process> apps = new ArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();

    /** Восстанавливает зависший флаг, исключает второго владельца и переживает падение с живой средой. */
    @Test
    void восстанавливаетЗапускИНеПодтверждаетНезавершённуюЗапись() throws Exception {
        Flyway.configure().dataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()).load().migrate();
        sql("UPDATE lab_resources SET invalidated=true WHERE kind='rest'");
        try {
            var first = startApp("first");
            int port = awaitReady(first, directory.resolve("first.log"));
            assertThat(number("SELECT resource_epoch FROM lab_resources WHERE kind='rest'")).isEqualTo(2);
            var second = startApp("duplicate");
            // Второй экземпляр не забирает практику у первого, но его сайт работает.
            await(() -> log("duplicate").contains("уже запущен другим локальным приложением"), second, directory.resolve("duplicate.log"));
            int duplicate = port("duplicate");
            assertThat(health(duplicate, "")).isEqualTo(200);
            assertThat(health(duplicate, "/practice")).isEqualTo(503);
            second.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            assertThat(healthy(port)).isTrue();
            assertThat(number("SELECT resource_epoch FROM lab_resources WHERE kind='rest'")).isEqualTo(2);
            try (var probe = LocalRestRuntimeLock.acquire("jdbc:postgresql://localhost/guard_" + UUID.randomUUID())) {
                assertThatThrownBy(LocalRestRuntimeLock::requireStopped).isInstanceOf(IllegalStateException.class).hasMessageContaining("PID");
            }
            UUID owner = UUID.randomUUID(), session = UUID.randomUUID();
            sql("INSERT INTO users(id,email,password_hash,name) VALUES (?,?,'unused-test-hash','Recovery test')", owner, owner + "@example.test");
            String fixture = "{\"trainingAuth\":\"none\",\"fixture\":{\"applications\":[{\"id\":1,\"client\":\"Анна\",\"product\":\"GYM\",\"status\":\"NEW\"}]}}";
            // Среда и её provisioning появляются атомарно, как в LabCoordinator.start.
            try (var connection = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
                connection.setAutoCommit(false);
                sql(connection, """
                    INSERT INTO lab_sessions(id,owner_id,context_id,lesson_revision_id,placement_id,activity_revision_id,
                      kind,purpose,resource_epoch,status,idle_until,absolute_until,provision_payload)
                    VALUES (?,?,?,'de000000-0000-4000-8000-000000000026',?,'de000000-0000-4000-8000-000000000206',
                      'rest','learner',2,'creating',now()+interval '30 minutes',now()+interval '60 minutes',CAST(? AS jsonb))
                    """, session, owner, UUID.randomUUID(), UUID.randomUUID(), fixture);
                sql(connection, """
                    INSERT INTO lab_jobs(id,session_id,owner_id,session_epoch,resource_epoch,kind,may_write,payload,status,
                      queue_deadline,execution_budget_ms)
                    VALUES (?,?,?,1,2,'provision',true,CAST(? AS jsonb),'queued',now()+interval '30 seconds',10000)
                    """, UUID.randomUUID(), session, owner, fixture);
                connection.commit();
            }
            await(() -> "ready".equals(value("SELECT status FROM lab_sessions WHERE id=?", session)), first, directory.resolve("first.log"));
            // Сбой одной практики: сайт отвечает, среда-сирота завершается, новое поколение поднимается само.
            var runtime = first.descendants().toList();
            assertThat(runtime).hasSizeGreaterThanOrEqualTo(2);
            first.children().findFirst().orElseThrow().destroyForcibly();
            await(() -> number("SELECT resource_epoch FROM lab_resources WHERE kind='rest'") == 3, first, directory.resolve("first.log"));
            assertThat(health(port, "")).isEqualTo(200);
            await(() -> healthy(port), first, directory.resolve("first.log"));
            assertThat(runtime).noneMatch(ProcessHandle::isAlive);
            assertThat(value("SELECT status FROM lab_sessions WHERE id=?", session)).isEqualTo("needs_recovery");
            // «Восстановить среду» работает и для среды, которой новый supervisor не видел.
            sql("UPDATE lab_sessions SET status='resetting',resource_epoch=3 WHERE id=?", session);
            sql("""
                    INSERT INTO lab_jobs(id,session_id,owner_id,session_epoch,resource_epoch,kind,may_write,payload,status,
                      queue_deadline,execution_budget_ms)
                    VALUES (?,?,?,1,3,'reset',true,CAST(? AS jsonb),'queued',now()+interval '30 seconds',10000)
                    """, UUID.randomUUID(), session, owner, fixture);
            await(() -> "ready".equals(value("SELECT status FROM lab_sessions WHERE id=?", session)), first, directory.resolve("first.log"));
            var children = first.descendants().toList();
            assertThat(children).hasSizeGreaterThanOrEqualTo(2);
            first.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            await(() -> children.stream().noneMatch(ProcessHandle::isAlive), null, directory.resolve("first.log"));
            // Изменение могло произойти до падения; допустим только outcome_unknown после подтверждения остановки.
            UUID unfinished = UUID.randomUUID();
            sql("""
                    INSERT INTO lab_jobs(id,session_id,owner_id,session_epoch,resource_epoch,kind,may_write,payload,status,
                      queue_deadline,execution_budget_ms,started_at,execution_deadline,lease_id,lease_until)
                    VALUES (?,?,?,2,3,'execute',true,'{}','running',now()+interval '5 minutes',10000,
                      now(),now()+interval '5 minutes',?,now()+interval '5 minutes')
                    """, unfinished, session, owner, UUID.randomUUID());
            var restarted = startApp("restarted");
            awaitReady(restarted, directory.resolve("restarted.log"));
            assertThat(number("SELECT resource_epoch FROM lab_resources WHERE kind='rest'")).isEqualTo(4);
            assertThat(value("SELECT status FROM lab_sessions WHERE id=?", session)).isEqualTo("needs_recovery");
            assertThat(value("SELECT status FROM lab_jobs WHERE id=?", unfinished)).isEqualTo("outcome_unknown");
            assertThat(value("SELECT stop_confirmed::text FROM lab_jobs WHERE id=?", unfinished)).isEqualTo("true");
            assertThat(number("SELECT count(*) FROM learning_activity_checks")).isZero();
        } finally { stopApps(); }
    }

    private void stopApps() throws Exception {
        for (var app : apps) {
            var children = app.descendants().toList();
            if (app.isAlive()) app.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            for (var child : children) {
                try { child.onExit().get(8, TimeUnit.SECONDS); }
                catch (java.util.concurrent.TimeoutException error) { child.destroyForcibly(); }
            }
        }
    }

    /** На сервере локальной блокировки нет: после аварийной остановки сайт всё равно поднимается вместе с практикой. */
    @Test
    void поднимаетсяПослеАварииВНастройкахСервера() throws Exception {
        Flyway.configure().dataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword()).load().migrate();
        sql("UPDATE lab_resources SET invalidated=true,online=false,supervisor_seen_at=now()-interval '1 minute' WHERE kind='rest'");
        long before = number("SELECT resource_epoch FROM lab_resources WHERE kind='rest'");
        try {
            awaitReady(startApp("server", false), directory.resolve("server.log"));
            assertThat(number("SELECT resource_epoch FROM lab_resources WHERE kind='rest'")).isEqualTo(before + 1);
        } finally { stopApps(); }
    }

    /** Зависимости те же, что у bootRun; секреты передаются только окружением. */
    private Process startApp(String name) throws Exception { return startApp(name, true); }

    private Process startApp(String name, boolean localRecovery) throws Exception {
        var executable = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        var builder = new ProcessBuilder(executable.toString(), "-Xmx256m", "-Dfile.encoding=UTF-8", "-cp",
                System.getProperty("analystgym.test.app.classpath"), AnalystGymApplication.class.getName(), "--server.port=0");
        var env = builder.environment();
        env.put("APP_DB_URL", DB.getJdbcUrl()); env.put("APP_DB_USER", DB.getUsername()); env.put("APP_DB_PASSWORD", DB.getPassword());
        env.put("FEATURES_INTERACTIVE_LESSONS_ENABLED", "true");
        env.put("LABS_ENABLED", "true"); env.put("LABS_REST_ENABLED", "true");
        env.put("LABS_CONTROL_LOCAL_ENABLED", "true"); env.put("LABS_CONTROL_MANAGED_ENABLED", "true");
        env.put("LABS_CONTROL_LOCAL_RECOVERY_ENABLED", Boolean.toString(localRecovery));
        env.put("LABS_CONTROL_SECRET", UUID.randomUUID().toString());
        env.put("LABS_RUNTIME_CLASSPATH", System.getProperty("analystgym.test.runtime.lib") + "/*");
        var process = builder.redirectErrorStream(true).redirectOutput(directory.resolve(name + ".log").toFile()).start();
        apps.add(process);
        return process;
    }

    private int awaitReady(Process process, Path log) throws Exception {
        String name = log.getFileName().toString().replace(".log", "");
        await(() -> port(name) != 0 && healthy(port(name)), process, log);
        return port(name);
    }

    private int port(String name) {
        var matcher = Pattern.compile("Tomcat started on port (\\d+)").matcher(log(name));
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    private String log(String name) {
        try { return Files.readString(directory.resolve(name + ".log")); }
        catch (java.io.IOException error) { throw new IllegalStateException(error); }
    }

    private boolean healthy(int port) { return health(port, "/practice") == 200; }

    private int health(int port, String group) {
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health" + group))
                    .timeout(Duration.ofSeconds(2)).build(), HttpResponse.BodyHandlers.ofString());
            return response.statusCode();
        } catch (java.io.IOException error) { return 0; }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }

    private void await(BooleanSupplier condition, Process process, Path log) throws Exception {
        for (int i = 0; i < 450; i++) {
            if (process != null && !process.isAlive()) throw new AssertionError(Files.readString(log));
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        throw new AssertionError("Не дождались состояния REST: " + Files.readString(log));
    }

    private void sql(String query, Object... parameters) throws Exception {
        try (var connection = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
            sql(connection, query, parameters);
        }
    }

    private void sql(java.sql.Connection connection, String query, Object... parameters) throws Exception {
        try (var statement = connection.prepareStatement(query)) {
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            statement.executeUpdate();
        }
    }

    private String value(String query, Object... parameters) {
        try (var connection = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var statement = connection.prepareStatement(query)) {
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            try (var rows = statement.executeQuery()) { rows.next(); return rows.getString(1); }
        } catch (java.sql.SQLException error) { throw new IllegalStateException(error); }
    }

    private long number(String query) { return Long.parseLong(value(query)); }
}
