package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.analystgym.labs.LabSettings.Kind.SQL;
import static ru.analystgym.labs.LabSettings.Kind.REST;

import java.util.UUID;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.labs.LabCoordinator;
import ru.analystgym.labs.LabHistoryRetention;
import ru.analystgym.labs.LabSettings;

/** Проверяет транзакции надзора и очереди на PostgreSQL. Исполнитель здесь заменён доверенным тестовым вызовом. */
@Testcontainers
@TestPropertySource(properties = {"labs.enabled=true", "labs.sql-enabled=true", "labs.rest-enabled=true",
        "labs.protection.watchdog-heartbeat-ms=30000",
        "labs.control.local-enabled=true"})
class InteractiveLabAdmissionIntegrationTest extends InteractiveLessonHttpTest {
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
    @Autowired LabHistoryRetention history;

    /** Среды соседних тестов не должны занимать места и очередь. */
    @BeforeEach
    void freeSeats() {
        db.sql("UPDATE lab_jobs SET status='cancelled',stop_confirmed=true,stopped_at=now() WHERE status IN ('queued','running')").update();
        db.sql("UPDATE lab_sessions SET status='closed' WHERE status NOT IN ('expired','failed','closed')").update();
    }

    /** Слот не возвращается после timeout без подтверждения, а поколение ограждает старые работы. */
    @Test
    void confirmedStopsAndGenerationsGateExecution() throws Exception {
        UUID owner = account().id();
        UUID other = account().id();
        var context = context(owner, SQL);
        assertThatThrownBy(() -> labs.start(context)).isInstanceOf(LessonProblem.class)
                .extracting("code").isEqualTo("supervision_unavailable");
        var heartbeat = "/internal/labs/SQL/heartbeat";
        expect(request("POST", heartbeat, null, Map.of("resourceEpoch", 1, "online", true), null, false), 404);
        var request = HttpRequest.newBuilder(uri(heartbeat)).header("Authorization", "Bearer " + CONTROL_SECRET)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"resourceEpoch\":1,\"online\":true}")).build();
        assertThat(body(expect(http.send(request, HttpResponse.BodyHandlers.ofString()), 200))
                .path("accepted").asBoolean()).isTrue();
        var session = labs.start(context);
        assertThat(session.status()).isEqualTo("creating");
        assertThat(labs.start(context).id()).isEqualTo(session.id());
        assertThatThrownBy(() -> labs.get(other, session.id())).isInstanceOf(LessonProblem.class);
        var provision = labs.claim(SQL, 1).orElseThrow();
        assertThat(provision.action()).isEqualTo("provision");
        assertThat(labs.finish(SQL, provision, true, null)).isTrue();

        var command = json.createObjectNode().put("sql", "UPDATE applications SET status = 'REVIEW'");
        var operation = labs.execute(owner, session.id(), 1, command, true);
        assertThatThrownBy(() -> labs.check(owner, session.id(), 1, null, null)).isInstanceOf(LessonProblem.class)
                .extracting("code").isEqualTo("operation_cutoff_conflict");
        var check = labs.check(owner, session.id(), 1, operation.operationId(), null);
        var running = labs.claim(SQL, 1).orElseThrow();
        assertThat(running.id()).isEqualTo(operation.operationId());
        assertThat(labs.claim(SQL, 1)).isEmpty();

        db.sql("UPDATE lab_jobs SET lease_until=now()-interval '1 second' WHERE id=?").param(running.id()).update();
        var stop = labs.dueStops(SQL, 1, 0).getFirst();
        assertThat(stop.reason()).isEqualTo("worker_lost");
        assertThat(labs.getOperation(owner, running.id()).stopConfirmed()).isFalse();
        assertThat(labs.get(owner, session.id()).status()).isEqualTo("stopping");
        assertThat(labs.claim(SQL, 1)).isEmpty();
        assertThat(labs.confirmStopped(SQL, stop)).isTrue();
        assertThat(labs.getOperation(owner, running.id()).status()).isEqualTo("outcome_unknown");
        assertThat(labs.getOperation(owner, check.operationId()).status()).isEqualTo("cancelled");
        assertThat(labs.finish(SQL, running, true, null)).isFalse();

        var reset = labs.reset(owner, session.id(), 1);
        var resetLease = labs.claim(SQL, 1).orElseThrow();
        assertThat(resetLease.id()).isEqualTo(reset.operationId());
        assertThat(labs.finish(SQL, resetLease, true, null)).isTrue();
        assertThat(labs.get(owner, session.id()).epoch()).isEqualTo(2);
        assertThatThrownBy(() -> labs.execute(owner, session.id(), 1, command, false)).isInstanceOf(LessonProblem.class)
                .extracting("code").isEqualTo("epoch_conflict");

        var newOp = labs.execute(owner, session.id(), 2, command, true);
        var newLease = labs.claim(SQL, 1).orElseThrow();
        assertThat(labs.invalidate(SQL, 1)).isTrue();
        assertThat(labs.claim(SQL, 1)).isEmpty();
        assertThat(labs.confirmResourceStopped(SQL, 1)).isEqualTo(2);
        assertThat(labs.finish(SQL, newLease, true, null)).isFalse();
        assertThat(labs.getOperation(owner, newOp.operationId()).status()).isEqualTo("outcome_unknown");
        assertThat(labs.get(owner, session.id()).status()).isEqualTo("needs_recovery");
        assertThat(labs.close(owner, session.id()).status()).isEqualTo("succeeded");
    }

    /** Резерв часового бюджета переживает сброс, а reset повторно получает исходную фикстуру. */
    @Test
    void preservesProvisionSnapshotAndBlocksOverBudget() throws Exception {
        UUID owner = account().id();
        assertThat(labs.heartbeat(REST, 1, true)).isTrue();
        var snapshot = json.createObjectNode().put("trainingAuth", "none");
        snapshot.putObject("fixture").putArray("applications");
        var session = labs.start(context(owner, REST), snapshot);
        var provision = labs.claim(REST, 1).orElseThrow();
        assertThat(provision.payload()).isEqualTo(snapshot);
        assertThat(labs.finish(REST, provision, true, null)).isTrue();
        var request = json.createObjectNode().put("method", "GET").put("path", "/applications");
        var operation = labs.execute(owner, session.id(), 1, request, false);
        db.sql("UPDATE lab_jobs SET execution_budget_ms=120000 WHERE id=?").param(operation.operationId()).update();
        assertThatThrownBy(() -> labs.execute(owner, session.id(), 1, request, false)).isInstanceOf(LessonProblem.class)
                .extracting("code").isEqualTo("resource_budget_exhausted");
        labs.reset(owner, session.id(), 1);
        var reset = labs.claim(REST, 1).orElseThrow();
        assertThat(reset.action()).isEqualTo("reset");
        assertThat(reset.payload()).isEqualTo(snapshot);
        assertThat(labs.finish(REST, reset, true, null)).isTrue();
        assertThat(labs.get(owner, session.id()).epoch()).isEqualTo(2);
        db.sql("UPDATE lab_jobs SET created_at=now()-interval '25 hours' WHERE id=?").param(operation.operationId()).update();
        db.sql("""
                UPDATE lab_sessions SET idle_until=now()-interval '25 hours',absolute_until=now()-interval '25 hours'
                WHERE id=?
                """).param(session.id()).update();
        history.purge();
        assertThat(db.sql("SELECT payload IS NULL FROM lab_jobs WHERE id=?")
                .param(operation.operationId()).query(Boolean.class).single()).isTrue();
        assertThat(labs.getOperation(owner, operation.operationId()).status()).isEqualTo("cancelled");
    }

    /** Подтверждение остановки нельзя применить к живому надзору или к сменившемуся поколению. */
    @Test
    void восстановлениеПовторноПроверяетНадзорИПоколение() {
        long epoch = labs.resourceStatus(REST).epoch();
        labs.heartbeat(REST, epoch, true);
        assertThatThrownBy(() -> labs.recoverManagedRest(epoch)).isInstanceOf(IllegalStateException.class);
        assertThat(labs.resourceStatus(REST).epoch()).isEqualTo(epoch);
        assertThat(labs.resourceStatus(REST).invalidated()).isFalse();
        labs.heartbeat(REST, epoch, false);
        assertThatThrownBy(() -> labs.recoverManagedRest(epoch - 1)).isInstanceOf(IllegalStateException.class);
        assertThat(labs.resourceStatus(REST).epoch()).isEqualTo(epoch);
        assertThat(labs.resourceStatus(REST).invalidated()).isFalse();
    }

    /** Простаивающая среда уступает место, занятая и недавняя остаются, а новая ждёт остановки старой. */
    @Test
    void простаивающаяСредаУступаетМестоНовомуУченику() throws Exception {
        long epoch = labs.resourceStatus(REST).epoch();
        assertThat(labs.heartbeat(REST, epoch, true)).isTrue();
        var owners = new java.util.ArrayList<UUID>();
        var seats = new java.util.ArrayList<LabCoordinator.Session>();
        for (int i = 0; i < 8; i++) {
            owners.add(account().id());
            seats.add(readyRest(owners.get(i), epoch));
        }
        UUID late = account().id();
        var lateContext = context(late, REST);
        assertThatThrownBy(() -> labs.start(lateContext)).isInstanceOf(LessonProblem.class)
                .hasMessageContaining("через 2 мин").extracting("code").isEqualTo("workspaces_busy");

        idleFor(seats.get(0).id(), 500);
        idleFor(seats.get(1).id(), 300);
        var busy = labs.execute(owners.get(0), seats.get(0).id(), 1,
                json.createObjectNode().put("method", "GET").put("path", "/applications"), false);
        db.sql("UPDATE lab_jobs SET created_at=now()-interval '400 seconds' WHERE id=?").param(busy.operationId()).update();

        var created = labs.start(lateContext);
        assertThat(labs.get(owners.get(0), seats.get(0).id()).status()).as("среда с работой в очереди").isEqualTo("ready");
        assertThat(labs.get(owners.get(1), seats.get(1).id()).status()).isEqualTo("stopping");
        assertThatThrownBy(() -> labs.execute(owners.get(1), seats.get(1).id(), 1, json.createObjectNode(), false))
                .isInstanceOf(LessonProblem.class).extracting("code").isEqualTo("session_expired");
        // Освобождаемое место уже обещано: второй опоздавший его не получает.
        var another = context(account().id(), REST);
        assertThatThrownBy(() -> labs.start(another)).isInstanceOf(LessonProblem.class)
                .extracting("code").isEqualTo("workspaces_busy");

        assertThat(labs.finish(REST, labs.claim(REST, epoch).orElseThrow(), true, null)).isTrue();
        var expire = labs.claim(REST, epoch).orElseThrow();
        assertThat(expire.action()).isEqualTo("expire");
        assertThat(expire.sessionId()).isEqualTo(seats.get(1).id());
        assertThat(labs.claim(REST, epoch)).isEmpty();
        assertThat(labs.finish(REST, expire, true, null)).isTrue();
        var provision = labs.claim(REST, epoch).orElseThrow();
        assertThat(provision.sessionId()).isEqualTo(created.id());
        assertThat(labs.finish(REST, provision, true, null)).isTrue();
    }

    /** Третий урок подряд не упирается в личный предел двух сред: закрывается самая давняя своя. */
    @Test
    void новаяСредаУченикаЗаменяетЕгоСамуюДавнюю() throws Exception {
        long epoch = labs.resourceStatus(REST).epoch();
        assertThat(labs.heartbeat(REST, epoch, true)).isTrue();
        UUID owner = account().id();
        var first = readyRest(owner, epoch);
        var second = readyRest(owner, epoch);
        idleFor(first.id(), 5);
        var third = labs.start(context(owner, REST));
        assertThat(labs.get(owner, first.id()).status()).isEqualTo("stopping");
        assertThat(labs.get(owner, second.id()).status()).isEqualTo("ready");
        assertThat(third.status()).isEqualTo("creating");
    }

    private LabCoordinator.Session readyRest(UUID owner, long epoch) {
        var session = labs.start(context(owner, REST));
        assertThat(labs.finish(REST, labs.claim(REST, epoch).orElseThrow(), true, null)).isTrue();
        return labs.get(owner, session.id());
    }

    private void idleFor(UUID session, int seconds) {
        db.sql("UPDATE lab_jobs SET created_at=now()-? * interval '1 second',stopped_at=now()-? * interval '1 second' WHERE session_id=?")
                .params(seconds, seconds, session).update();
    }

    private LabCoordinator.Context context(UUID owner, LabSettings.Kind kind) {
        UUID course = UUID.randomUUID();
        UUID lesson = UUID.randomUUID();
        UUID activity = UUID.randomUUID();
        UUID revision = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_courses(id,slug,title,description,audience,outcomes)
                VALUES (?,?,'Курс','Описание','Аудитория','[]')
                """).params(course, "lab-sandbox-" + course).update();
        db.sql("INSERT INTO lesson_documents(id,course_id,lesson_id,document) VALUES (?,?,?,'{}')")
                .params(revision, course, lesson).update();
        db.sql("INSERT INTO lesson_activities(id,kind,author_config) VALUES (?,?,'{}')")
                .params(activity, kind.key()).update();
        UUID activityRevision = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
                VALUES (?,?,?,0,'{}')
                """).params(activityRevision, activity, kind.key()).update();
        return new LabCoordinator.Context(owner, UUID.randomUUID(), revision, UUID.randomUUID(), activityRevision, kind, "learner");
    }
}
