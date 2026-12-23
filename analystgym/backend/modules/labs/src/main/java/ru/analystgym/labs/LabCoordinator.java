package ru.analystgym.labs;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.courses.CourseCommands;

/** Управляет резервами и поколениями среды. Истечение lease не доказывает остановку. */
@Service
public class LabCoordinator {
    private static final String LIVE = "status NOT IN ('expired','failed','closed')";
    /** Среда занимает место, пока её остановка не поставлена в очередь. */
    private static final String HOLDS_SEAT = "s." + LIVE + """
             AND NOT (s.status='stopping' AND EXISTS (SELECT 1 FROM lab_jobs e WHERE e.session_id=s.id
                AND e.kind IN ('close','expire') AND e.status IN ('queued','running')))
            """;
    /** Последнее действие в среде: чтение и опрос сюда не входят. */
    private static final String LAST_ACTION = """
            COALESCE((SELECT MAX(COALESCE(a.stopped_at,a.created_at)) FROM lab_jobs a WHERE a.session_id=s.id),s.created_at)
            """;
    private static final String JOB_COLUMNS = "*,payload::text AS payload_text,result::text AS result_text";
    private final JdbcClient db;
    private final LabSettings limits;
    private final CourseCommands json;
    private final RestLabResults restResults;

    public LabCoordinator(JdbcClient db, LabSettings limits, CourseCommands json, RestLabResults restResults) {
        this.db = db;
        this.limits = limits;
        this.json = json;
        this.restResults = restResults;
    }

    /** Контекст создаётся из проверенной сервером редакции, не из полей HTTP-команды. */
    public record Context(UUID owner, UUID context, UUID lessonRevision, UUID placement, UUID activityRevision,
                          LabSettings.Kind kind, String purpose) { }
    /** Данные владельца о состоянии среды. */
    public record Session(UUID id, String kind, String status, long epoch, long resourceEpoch, long version,
                          Instant idleUntil, Instant absoluteUntil, UUID lastAcceptedOperationId) { }
    /** Владение и привязка сессии к неизменяемому размещению. */
    public record Binding(Session session, UUID contextId, UUID placementId, UUID revisionId, String purpose) { }
    /** Публичный результат операции без payload и lease. */
    public record Operation(UUID operationId, UUID sessionId, long epoch, String kind, String status, String statusUrl,
                            Instant startedAt, Instant executionDeadlineAt, String stopReason, boolean stopConfirmed,
                            Instant stoppedAt, JsonNode result) { }
    /** Приватная выданная задача для доверенного рантайма. */
    public record Lease(UUID id, UUID sessionId, UUID leaseId, UUID activityRevisionId, long epoch, long resourceEpoch,
                        String kind, String purpose, String action, Instant executionDeadline, JsonNode payload) { }
    /** Команда supervisor, которую ещё нужно подтвердить средствами контроля процесса. */
    public record Stop(UUID operationId, UUID sessionId, UUID leaseId, long epoch, long resourceEpoch,
                       String reason, Instant executionDeadline) { }

    /** Возвращает существующую среду или атомарно резервирует новую. */
    @Transactional
    public Session start(Context context) {
        return start(context, null);
    }

    /** Закрепляет серверную конфигурацию provisioning на весь срок учебной среды. */
    @Transactional
    public Session start(Context context, JsonNode provisionPayload) {
        var resource = admission(context.kind());
        db.sql("SELECT id FROM users WHERE id=? FOR UPDATE").param(context.owner()).query(UUID.class)
                .optional().orElseThrow(LessonProblem::missing);
        var existing = db.sql("""
                SELECT * FROM lab_sessions WHERE owner_id=? AND context_id=? AND lesson_revision_id=?
                    AND placement_id=? AND purpose=? AND
                """ + LIVE).params(context.owner(), context.context(), context.lessonRevision(), context.placement(), context.purpose())
                .query(this::session).optional();
        if (existing.isPresent()) return existing.get();
        int workspaceLimit = context.kind() == LabSettings.Kind.SQL
                ? limits.admission().sqlLearningWorkspaces() : limits.admission().restLearningWorkspaces();
        boolean yields = context.kind() == LabSettings.Kind.REST;
        if (ownerSeats(context.owner()) >= limits.sessions().perUserLive()
                && !(yields && yieldSeat(context.kind(), resource.epoch(), context.owner(), 0))) {
            throw exhausted();
        }
        if (seats(context.kind()) >= workspaceLimit
                && !(yields && yieldSeat(context.kind(), resource.epoch(), null, limits.sessions().yieldAfterSeconds()))) {
            throw yields ? workspacesBusy(context.kind()) : exhausted();
        }
        reserve(context.owner(), "provision", limits.admission().perUserStartsPerMinute());
        reserveExecution(context.owner(), limits.sessions().provisionTimeoutMs());
        UUID id = UUID.randomUUID();
        Session session = db.sql("""
                INSERT INTO lab_sessions(id,owner_id,context_id,lesson_revision_id,placement_id,activity_revision_id,
                   kind,purpose,resource_epoch,status,idle_until,absolute_until,provision_payload)
                VALUES (?,?,?,?,?,?,?,?,?,'creating',
                   now()+? * interval '1 second',now()+? * interval '1 second',CAST(? AS jsonb)) RETURNING *
                """).params(id, context.owner(), context.context(), context.lessonRevision(), context.placement(),
                        context.activityRevision(), context.kind().key(), context.purpose(), resource.epoch(),
                        limits.sessions().idleTtlSeconds(), limits.sessions().absoluteTtlSeconds(),
                        encode(provisionPayload, limits.protection().maxJobPayloadBytes()))
                .query(this::session).single();
        enqueue(context.owner(), session, "provision", true, provisionPayload, limits.sessions().provisionTimeoutMs());
        return session;
    }

    /** Места владельца без тех, что уже освобождаются. */
    private long ownerSeats(UUID owner) {
        return db.sql("SELECT count(*) FROM lab_sessions s WHERE s.owner_id=? AND " + HOLDS_SEAT)
                .param(owner).query(Long.class).single();
    }

    /** Занятые места этого вида без тех, что уже освобождаются. */
    private long seats(LabSettings.Kind kind) {
        return db.sql("SELECT count(*) FROM lab_sessions s WHERE s.kind=? AND " + HOLDS_SEAT)
                .param(kind.key()).query(Long.class).single();
    }

    /**
     * Освобождает место, где дольше всех ничего не делали. Среда с работой в очереди не уступает.
     * Новая среда не запустится раньше остановки старой: claim соблюдает порядок задач.
     */
    private boolean yieldSeat(LabSettings.Kind kind, long epoch, UUID owner, int idleSeconds) {
        var idle = db.sql("""
                SELECT s.* FROM lab_sessions s WHERE s.kind=? AND (CAST(? AS uuid) IS NULL OR s.owner_id=?)
                    AND s.status IN ('ready','needs_recovery')
                    AND NOT EXISTS (SELECT 1 FROM lab_jobs j WHERE j.session_id=s.id AND j.status IN ('queued','running'))
                    AND
                """ + LAST_ACTION + """
                    <= now()-? * interval '1 second'
                ORDER BY
                """ + LAST_ACTION + """
                LIMIT 1 FOR UPDATE OF s
                """).params(kind.key(), owner, owner, idleSeconds)
                .query((r, i) -> new Expiring(r.getObject("owner_id", UUID.class), session(r, i))).optional();
        if (idle.isEmpty()) return false;
        var session = idle.get().session();
        // У среды прежнего поколения процесса уже нет, останавливать нечего.
        boolean stopped = session.resourceEpoch() < epoch;
        db.sql("UPDATE lab_sessions SET status=?,idle_until=LEAST(idle_until,now()),version=version+1 WHERE id=?")
                .params(stopped ? "expired" : "stopping", session.id()).update();
        if (!stopped) enqueue(idle.get().owner(), session, "expire", true, null, limits.sessions().provisionTimeoutMs());
        return true;
    }

    /** Говорит, когда освободится ближайшее место, если его ученик ничего не будет делать. */
    private LessonProblem workspacesBusy(LabSettings.Kind kind) {
        long seconds = db.sql("SELECT COALESCE(CEIL(extract(epoch FROM MIN(" + LAST_ACTION + ")-now())),0)::bigint"
                + " FROM lab_sessions s WHERE s.kind=? AND " + HOLDS_SEAT).param(kind.key()).query(Long.class).single()
                + limits.sessions().yieldAfterSeconds();
        long minutes = Math.max(1, (seconds + 59) / 60);
        return new LessonProblem(HttpStatus.TOO_MANY_REQUESTS, "workspaces_busy",
                "Сейчас все учебные места заняты. Попробуйте снова примерно через " + minutes
                        + " мин. Ваш запрос сохранён.", List.of());
    }

    /** Фиксирует очередное намеренное исполнение и его неизменяемый payload. */
    @Transactional
    public Operation execute(UUID owner, UUID id, long expected, JsonNode payload, boolean mayWrite) {
        var session = ready(owner, id, expected);
        reserve(owner, "execute", limits.admission().perUserOperationsPerMinute());
        int budget = limits.executionMs(kind(session.kind()));
        reserveExecution(owner, budget);
        var operation = enqueue(owner, session, "execute", mayWrite, payload, budget);
        db.sql("UPDATE lab_sessions SET last_accepted_operation_id=?,version=version+1 WHERE id=?")
                .params(operation.operationId(), id).update();
        return operation;
    }

    /** Check ставится после последнего принятого execute под той же блокировкой сессии. */
    @Transactional
    public Operation check(UUID owner, UUID id, long expected, UUID cutoff, JsonNode snapshot) {
        var session = ready(owner, id, expected);
        if (cutoff != null && db.sql("""
                SELECT id FROM lab_jobs WHERE id=? AND session_id=? AND owner_id=? AND kind='execute'
                """).params(cutoff, id, owner).query(UUID.class).optional().isEmpty()) throw LessonProblem.missing();
        if (!Objects.equals(cutoff, session.lastAcceptedOperationId())) {
            throw LessonProblem.conflict("operation_cutoff_conflict", "Состояние изменилось после выбранной команды");
        }
        reserve(owner, "check", limits.admission().perUserChecksPerMinute());
        int budget = limits.executionMs(kind(session.kind()));
        reserveExecution(owner, budget);
        return enqueue(owner, session, "check", false, snapshot, budget);
    }

    /** Ставит эталон сразу после provision и только в новой авторской среде. */
    @Transactional
    public Operation restPreflight(UUID owner, UUID sessionId, JsonNode payload) {
        admission(LabSettings.Kind.REST);
        var session = lockSession(owner, sessionId);
        boolean fresh = db.sql("""
                SELECT s.purpose='preview' AND NOT EXISTS (
                    SELECT 1 FROM lab_jobs j WHERE j.session_id=s.id AND j.kind<>'provision')
                FROM lab_sessions s WHERE s.id=?
                """).param(session.id()).query(Boolean.class).single();
        if (!fresh || !"rest".equals(session.kind()) || !List.of("creating", "ready").contains(session.status())) {
            throw LessonProblem.conflict("session_stopping", "Для эталона нужна новая чистая среда");
        }
        reserve(owner, "rest_preflight", limits.admission().perUserChecksPerMinute());
        int budget = limits.executionMs(LabSettings.Kind.REST);
        reserveExecution(owner, budget);
        return enqueue(owner, session, "rest_preflight", true, payload, budget);
    }

    /** Останавливает старые действия до выдачи задачи на новый epoch. */
    @Transactional
    public Operation reset(UUID owner, UUID id, long expected) {
        var current = get(owner, id);
        var resource = admission(kind(current.kind()));
        var session = lockSession(owner, id);
        requireEpoch(session, expected);
        if (!(session.status().equals("ready") || session.status().equals("needs_recovery"))
                || !session.absoluteUntil().isAfter(Instant.now())) {
            throw LessonProblem.conflict("session_stopping", "Подождите завершения предыдущего действия");
        }
        reserve(owner, "reset", limits.admission().perUserResetsPerMinute());
        requestStop(id, "reset");
        db.sql("UPDATE lab_sessions SET status='resetting',resource_epoch=?,version=version+1 WHERE id=?")
                .params(resource.epoch(), id).update();
        String payload = db.sql("SELECT provision_payload::text FROM lab_sessions WHERE id=?")
                .param(id).query((row, index) -> row.getString(1)).optional().orElse(null);
        return enqueue(owner, get(owner, id), "reset", true, node(payload), limits.sessions().provisionTimeoutMs());
    }

    /** Закрытие освобождает резерв только после подтверждения уничтожения среды. */
    @Transactional
    public Operation close(UUID owner, UUID id) {
        return close(owner, id, null);
    }

    /** Сверяет поколение в транзакции закрытия, если команда пришла из портала. */
    @Transactional
    public Operation close(UUID owner, UUID id, Long expected) {
        var current = get(owner, id);
        lockGlobal();
        var resource = lockResource(kind(current.kind()));
        var session = lockSession(owner, id);
        if (expected != null) requireEpoch(session, expected);
        var closing = db.sql("""
                SELECT id FROM lab_jobs WHERE session_id=? AND kind='close'
                    AND status IN ('queued','running','succeeded') ORDER BY sequence DESC LIMIT 1
                """).param(id).query(UUID.class).optional();
        if (closing.isPresent()) return getOperation(owner, closing.get());
        if (List.of("expired", "closed", "failed").contains(session.status())) throw LessonProblem.missing();
        requestStop(id, "close");
        if (session.resourceEpoch() < resource.epoch()) {
            var operation = enqueue(owner, session, "close", true, null, limits.sessions().provisionTimeoutMs());
            db.sql("UPDATE lab_sessions SET status='closed',version=version+1 WHERE id=?").param(id).update();
            db.sql("""
                    UPDATE lab_jobs SET status='succeeded',stop_confirmed=true,stopped_at=now() WHERE id=?
                    """).param(operation.operationId()).update();
            return getOperation(owner, operation.operationId());
        }
        db.sql("UPDATE lab_sessions SET status='stopping',version=version+1 WHERE id=?").param(id).update();
        return enqueue(owner, session, "close", true, null, limits.sessions().provisionTimeoutMs());
    }

    /** Просит остановить работу. Операция остаётся занятой до ответа supervisor. */
    @Transactional
    public Operation cancel(UUID owner, UUID id) {
        var operation = getOperation(owner, id);
        var current = get(owner, operation.sessionId());
        lockResource(kind(current.kind()));
        lockSession(owner, current.id());
        db.sql("""
                UPDATE lab_jobs SET status='cancelled',stop_reason='manual_cancel',stop_confirmed=true,stopped_at=now()
                WHERE id=? AND status='queued' AND kind IN ('execute','check')
                """).param(id).update();
        int stopping = db.sql("""
                UPDATE lab_jobs SET stop_reason=COALESCE(stop_reason,'manual_cancel')
                WHERE id=? AND status='running' AND kind IN ('execute','check')
                """).param(id).update();
        if (stopping > 0) db.sql("""
                UPDATE lab_sessions SET status='stopping',version=version+1 WHERE id=? AND status='ready'
                """).param(current.id()).update();
        return getOperation(owner, id);
    }

    /** Статус проверяется по владельцу, чтение не сдвигает TTL. */
    public Session get(UUID owner, UUID id) {
        return db.sql("SELECT * FROM lab_sessions WHERE id=? AND owner_id=?")
                .params(id, owner).query(this::session).optional().orElseThrow(LessonProblem::missing);
    }

    /** Возвращает владельцу закреплённый контекст для повторной проверки доступа. */
    public Binding binding(UUID owner, UUID id) {
        return db.sql("SELECT * FROM lab_sessions WHERE id=? AND owner_id=?")
                .params(id, owner).query((row, index) -> new Binding(session(row, index), row.getObject("context_id", UUID.class),
                        row.getObject("placement_id", UUID.class), row.getObject("activity_revision_id", UUID.class),
                        row.getString("purpose"))).optional().orElseThrow(LessonProblem::missing);
    }

    /** Показывает только живые резервы этого владельца. */
    public List<Session> sessions(UUID owner) {
        return db.sql("SELECT * FROM lab_sessions WHERE owner_id=? AND " + LIVE + " ORDER BY created_at DESC")
                .param(owner).query(this::session).list();
    }

    /** Чтение результата не выдаёт секреты и адреса среды. */
    public Operation getOperation(UUID owner, UUID id) {
        return db.sql("SELECT " + JOB_COLUMNS + " FROM lab_jobs WHERE id=? AND owner_id=?")
                .params(id, owner).query(this::operation).optional().orElseThrow(LessonProblem::missing);
    }

    /** Состояние надзора без служебных секретов и пользовательских данных. */
    public record ResourceStatus(long epoch, boolean fresh, boolean invalidated) { }

    /** Читает текущее поколение для управляемого локального процесса и проверки готовности. */
    @Transactional
    public ResourceStatus resourceStatus(LabSettings.Kind kind) {
        var resource = lockResource(kind);
        return new ResourceStatus(resource.epoch(), resource.fresh(limits.protection().watchdogHeartbeatMs()), resource.invalidated());
    }

    /** Не подхватывает занятое или неподтверждённо остановленное поколение чужого процесса. */
    @Transactional
    public long managedRestEpoch() {
        var resource = lockResource(LabSettings.Kind.REST);
        boolean live = db.sql("SELECT EXISTS (SELECT 1 FROM lab_sessions WHERE kind='rest' AND resource_epoch=? AND " + LIVE + ")")
                .param(resource.epoch()).query(Boolean.class).single();
        if (resource.fresh(limits.protection().watchdogHeartbeatMs()) || resource.invalidated() || live) {
            throw new IllegalStateException("REST-ресурс уже занят или требует подтверждённого восстановления");
        }
        return resource.epoch();
    }

    /** Вызывается локальным владельцем только после проверки фактического отсутствия старых процессов. */
    @Transactional
    public long recoverManagedRest(long expectedEpoch) {
        var resource = lockResource(LabSettings.Kind.REST);
        if (resource.epoch() != expectedEpoch || resource.fresh(limits.protection().watchdogHeartbeatMs())) {
            throw new IllegalStateException("REST-ресурс изменился или надзор ещё работает; восстановление отменено");
        }
        invalidate(LabSettings.Kind.REST, expectedEpoch);
        return confirmResourceStopped(LabSettings.Kind.REST, expectedEpoch);
    }

    /** Закрывает выдачу новых работ до снимка дочерних процессов; выполняющаяся работа требует подтверждения supervisor. */
    @Transactional
    public boolean quiesceManagedRest(long epoch) {
        var resource = lockResource(LabSettings.Kind.REST);
        if (resource.epoch() != epoch) return false;
        db.sql("UPDATE lab_resources SET invalidated=true,online=false WHERE kind='rest'").update();
        return !db.sql("SELECT EXISTS (SELECT 1 FROM lab_jobs j JOIN lab_sessions s ON s.id=j.session_id "
                + "WHERE s.kind='rest' AND j.resource_epoch=? AND j.status='running')")
                .param(epoch).query(Boolean.class).single();
    }

    /** Обновляет heartbeat только для точного поколения. */
    @Transactional
    public boolean heartbeat(LabSettings.Kind kind, long epoch, boolean online) {
        lockResource(kind);
        return db.sql("""
                UPDATE lab_resources SET supervisor_seen_at=now(),online=?
                WHERE kind=? AND resource_epoch=? AND NOT invalidated
                """).params(online, kind.key(), epoch).update() == 1;
    }

    /** Берёт следующую работу, не перераздавая незавершённую lease. */
    @Transactional
    public Optional<Lease> claim(LabSettings.Kind kind, long epoch) {
        lockGlobal();
        var resource = lockResource(kind);
        if (resource.epoch() != epoch || !resource.fresh(limits.protection().watchdogHeartbeatMs())) return Optional.empty();
        expireUnstarted(kind);
        queueExpiredSessions(kind, epoch);
        if (running(null, null) >= limits.admission().runningOperations()) return Optional.empty();
        var candidate = db.sql("""
                SELECT j.id,j.session_id,j.session_epoch,j.resource_epoch,j.kind,s.activity_revision_id,s.purpose
                FROM lab_jobs j JOIN lab_sessions s ON s.id=j.session_id
                WHERE s.kind=? AND j.status='queued' AND j.session_epoch=s.epoch AND j.resource_epoch=?
                AND (j.kind IN ('close','expire') OR j.queue_deadline>now())
                AND ((j.kind='provision' AND s.status='creating') OR (j.kind='reset' AND s.status='resetting')
                     OR (j.kind IN ('execute','check','rest_preflight') AND s.status='ready')
                     OR (j.kind IN ('close','expire') AND s.status='stopping'))
                AND NOT EXISTS (
                    SELECT 1 FROM lab_jobs earlier WHERE earlier.session_id=s.id
                    AND (earlier.status='running' OR (earlier.status='queued' AND earlier.sequence<j.sequence)))
                AND (j.kind<>'provision' OR NOT EXISTS (
                    SELECT 1 FROM lab_jobs leaving JOIN lab_sessions old ON old.id=leaving.session_id
                    WHERE old.kind=s.kind AND leaving.kind IN ('close','expire') AND leaving.resource_epoch=j.resource_epoch
                    AND leaving.status IN ('queued','running') AND leaving.sequence<j.sequence))
                ORDER BY j.sequence LIMIT ?
                """).params(kind.key(), epoch, limits.admission().maxQueued()).query((r, i) ->
                new Candidate(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getLong(3), r.getLong(4),
                        r.getString(5), r.getObject(6, UUID.class), r.getString(7))).list()
                .stream().filter(job -> allowedToClaim(kind, job.action())).findFirst();
        if (candidate.isEmpty()) return Optional.empty();
        var job = candidate.get();
        UUID lease = UUID.randomUUID();
        return db.sql("""
                UPDATE lab_jobs SET status='running',lease_id=?,started_at=now(),
                    execution_deadline=now()+execution_budget_ms * interval '1 millisecond',
                    lease_until=now()+? * interval '1 millisecond'
                WHERE id=? RETURNING execution_deadline,payload::text
                """).params(lease, limits.protection().watchdogHeartbeatMs() * 4L, job.id())
                .query((r, i) -> new Lease(job.id(), job.session(), lease, job.activity(), job.epoch(),
                        job.resourceEpoch(), kind.key(), job.purpose(), job.action(), time(r, "execution_deadline"),
                        node(r.getString(2)))).optional();
    }

    /** Продлевает наблюдение, но не общий deadline. */
    @Transactional
    public boolean renew(LabSettings.Kind kind, Lease lease) {
        var resource = lockResource(kind);
        if (resource.epoch() != lease.resourceEpoch()) return false;
        return db.sql("""
                UPDATE lab_jobs SET lease_until=LEAST(execution_deadline,now()+? * interval '1 millisecond')
                WHERE id=? AND session_id=? AND lease_id=? AND status='running'
                    AND session_epoch=? AND resource_epoch=? AND stop_reason IS NULL AND execution_deadline>now()
                    AND EXISTS (SELECT 1 FROM lab_sessions WHERE id=session_id AND kind=?)
                """).params(limits.protection().watchdogHeartbeatMs() * 4L, lease.id(), lease.sessionId(),
                        lease.leaseId(), lease.epoch(), lease.resourceEpoch(), kind.key()).update() == 1;
    }

    /** Отмечает работы для принудительной остановки. Никогда не возвращает слот сам. */
    @Transactional
    public List<Stop> dueStops(LabSettings.Kind kind, long epoch, int cancelEarlyMs) {
        var resource = lockResource(kind);
        if (resource.epoch() != epoch) return List.of();
        var stops = db.sql("""
                UPDATE lab_jobs j SET stop_reason=COALESCE(j.stop_reason,
                    CASE WHEN j.execution_deadline<=now()+? * interval '1 millisecond'
                        THEN 'execution_deadline' ELSE 'worker_lost' END)
                FROM lab_sessions s WHERE s.id=j.session_id AND s.kind=? AND j.resource_epoch=? AND j.status='running'
                    AND (j.stop_reason IS NOT NULL OR j.execution_deadline<=now()+? * interval '1 millisecond'
                        OR j.lease_until<=now())
                RETURNING j.id,j.session_id,j.lease_id,j.session_epoch,j.resource_epoch,j.stop_reason,j.execution_deadline
                """).params(cancelEarlyMs, kind.key(), epoch, cancelEarlyMs).query((r, i) ->
                new Stop(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getObject(3, UUID.class),
                        r.getLong(4), r.getLong(5), r.getString(6), r.getTimestamp(7).toInstant())).list();
        for (var stop : stops) db.sql("""
                UPDATE lab_sessions SET status='stopping',version=version+1 WHERE id=? AND status='ready'
                """).param(stop.sessionId()).update();
        return stops;
    }

    /** Принимает завершение работы только для точных lease и epoch. */
    @Transactional
    public boolean finish(LabSettings.Kind kind, Lease lease, boolean success, JsonNode result) {
        var resource = lockResource(kind);
        if (resource.epoch() != lease.resourceEpoch()) return false;
        var job = db.sql("""
                UPDATE lab_jobs SET status=?,result=CAST(? AS jsonb),stop_confirmed=true,stopped_at=now()
                WHERE id=? AND session_id=? AND lease_id=? AND session_epoch=? AND resource_epoch=? AND status='running'
                    AND stop_reason IS NULL AND lease_until>now() AND execution_deadline>now()
                    AND EXISTS (SELECT 1 FROM lab_sessions WHERE id=session_id AND kind=?)
                RETURNING kind
                """).params(success ? "succeeded" : "failed", encode(result, limits.protection().maxJobResultBytes()), lease.id(),
                        lease.sessionId(), lease.leaseId(), lease.epoch(), lease.resourceEpoch(), kind.key()).query(String.class).optional();
        if (job.isEmpty()) return false;
        var action = job.get();
        if (kind == LabSettings.Kind.REST && (action.equals("check") || action.equals("rest_preflight"))) {
            restResults.finish(lease.id(), lease.sessionId(), action, success ? result : null);
        } else if (result != null && result.isObject() && result.has("download")) {
            // Байты закрытого протокола никогда не возвращаются в JSON операции.
            var cleaned = ((com.fasterxml.jackson.databind.node.ObjectNode) result).deepCopy();
            cleaned.remove("download");
            db.sql("UPDATE lab_jobs SET result=CAST(? AS jsonb) WHERE id=?").params(json.write(cleaned), lease.id()).update();
        }
        String status = switch (action) {
            case "provision" -> success ? "ready" : "needs_recovery";
            case "reset" -> success ? "ready" : "needs_recovery";
            case "close" -> success ? "closed" : "needs_recovery";
            case "expire" -> success ? "expired" : "needs_recovery";
            case "rest_preflight" -> "stopping";
            default -> success ? "ready" : "needs_recovery";
        };
        db.sql("""
                UPDATE lab_sessions SET status=?,version=version+1,
                    epoch=epoch+?,last_accepted_operation_id=CASE WHEN ? THEN NULL ELSE last_accepted_operation_id END,
                    idle_until=CASE WHEN ? THEN LEAST(absolute_until,now()+? * interval '1 second') ELSE idle_until END
                WHERE id=? AND epoch=? AND resource_epoch=?
                """).params(status, success && action.equals("reset") ? 1 : 0, success && action.equals("reset"),
                        success && status.equals("ready"), limits.sessions().idleTtlSeconds(), lease.sessionId(),
                        lease.epoch(), lease.resourceEpoch()).update();
        if (action.equals("rest_preflight")) {
            UUID owner = db.sql("SELECT owner_id FROM lab_sessions WHERE id=?")
                    .param(lease.sessionId()).query(UUID.class).single();
            enqueue(owner, get(owner, lease.sessionId()), "expire", true, null, limits.sessions().provisionTimeoutMs());
        }
        return true;
    }

    /** Подтверждённая остановка неизвестной записи требует reset и не ставит её в очередь снова. */
    @Transactional
    public boolean confirmStopped(LabSettings.Kind kind, Stop stop) {
        var resource = lockResource(kind);
        if (resource.epoch() != stop.resourceEpoch()) return false;
        var stopped = db.sql("""
                UPDATE lab_jobs SET status=CASE WHEN may_write THEN 'outcome_unknown'
                    WHEN stop_reason='manual_cancel' THEN 'cancelled' ELSE 'timed_out' END,
                    stop_confirmed=true,stopped_at=now()
                WHERE id=? AND session_id=? AND lease_id=? AND session_epoch=? AND resource_epoch=?
                    AND stop_reason IS NOT NULL AND status='running'
                    AND EXISTS (SELECT 1 FROM lab_sessions WHERE id=session_id AND kind=?)
                RETURNING may_write
                """).params(stop.operationId(), stop.sessionId(), stop.leaseId(), stop.epoch(), stop.resourceEpoch(), kind.key())
                .query(Boolean.class).optional();
        if (stopped.isEmpty()) return false;
        // Локальный REST supervisor завершает процесс среды целиком. Повтор требует чистой среды.
        boolean needsRecovery = stopped.get() || kind == LabSettings.Kind.REST;
        if (needsRecovery) cancelQueuedWork(stop.sessionId());
        db.sql("""
                UPDATE lab_sessions SET status=CASE WHEN status='resetting' OR EXISTS (
                   SELECT 1 FROM lab_jobs WHERE session_id=? AND kind IN ('close','expire') AND status='queued') THEN status
                   WHEN ? THEN 'needs_recovery' ELSE 'ready' END,version=version+1
                WHERE id=? AND epoch=? AND resource_epoch=?
                """).params(stop.sessionId(), needsRecovery, stop.sessionId(), stop.epoch(), stop.resourceEpoch()).update();
        return true;
    }

    /** Закрывает admission до независимого подтверждения остановки целого ресурса. */
    @Transactional
    public boolean invalidate(LabSettings.Kind kind, long epoch) {
        lockResource(kind);
        return db.sql("UPDATE lab_resources SET online=false,invalidated=true WHERE kind=? AND resource_epoch=?")
                .params(kind.key(), epoch).update() == 1;
    }

    /** Повышает поколение только по команде control plane после подтверждённой остановки. */
    @Transactional
    public long confirmResourceStopped(LabSettings.Kind kind, long epoch) {
        var resource = lockResource(kind);
        if (resource.epoch() != epoch || !resource.invalidated()) throw staleEpoch();
        db.sql("""
                UPDATE lab_jobs j SET status=CASE WHEN j.status='running' AND j.may_write THEN 'outcome_unknown'
                    ELSE 'cancelled' END,stop_reason='resource_lost',stop_confirmed=true,stopped_at=now()
                FROM lab_sessions s WHERE s.id=j.session_id AND s.kind=? AND j.resource_epoch=?
                    AND j.status IN ('queued','running')
                """).params(kind.key(), epoch).update();
        db.sql("UPDATE lab_sessions SET status='needs_recovery',version=version+1 WHERE kind=? AND resource_epoch=? AND " + LIVE)
                .params(kind.key(), epoch).update();
        return db.sql("""
                UPDATE lab_resources SET resource_epoch=resource_epoch+1,supervisor_seen_at=NULL,invalidated=false,online=false
                WHERE kind=? RETURNING resource_epoch
                """).param(kind.key()).query(Long.class).single();
    }

    private Resource admission(LabSettings.Kind kind) {
        limits.requireEnabled(kind);
        lockGlobal();
        var resource = lockResource(kind);
        if (!resource.fresh(limits.protection().watchdogHeartbeatMs())) {
            throw new LessonProblem(HttpStatus.SERVICE_UNAVAILABLE, "supervision_unavailable",
                    "Практика перезапускается. Попробуйте снова через минуту: ваш запрос сохранён.", List.of());
        }
        return resource;
    }

    private void lockGlobal() {
        db.sql("SELECT singleton FROM lab_admission_lock FOR UPDATE").query(Boolean.class).single();
    }

    private Resource lockResource(LabSettings.Kind kind) {
        return db.sql("SELECT resource_epoch,online,invalidated,supervisor_seen_at FROM lab_resources WHERE kind=? FOR UPDATE")
                .param(kind.key()).query((r, i) -> new Resource(r.getLong(1), r.getBoolean(2), r.getBoolean(3),
                        time(r, "supervisor_seen_at"))).single();
    }

    private Session ready(UUID owner, UUID id, long expected) {
        var resource = admission(kind(get(owner, id).kind()));
        var session = lockSession(owner, id);
        requireEpoch(session, expected);
        if (session.resourceEpoch() != resource.epoch() || "needs_recovery".equals(session.status())) {
            throw LessonProblem.conflict("session_recovery_required", "Восстановите среду через сброс");
        }
        if (!session.idleUntil().isAfter(Instant.now())) {
            throw new LessonProblem(HttpStatus.GONE, "session_expired", "Время жизни среды истекло", List.of());
        }
        if (!"ready".equals(session.status())) {
            throw LessonProblem.conflict("session_stopping", "Среда ещё не готова");
        }
        return session;
    }

    private Session lockSession(UUID owner, UUID id) {
        return db.sql("SELECT * FROM lab_sessions WHERE id=? AND owner_id=? FOR UPDATE")
                .params(id, owner).query(this::session).optional().orElseThrow(LessonProblem::missing);
    }

    private void reserve(UUID owner, String action, int perMinute) {
        ensureCapacity(db.sql("SELECT count(*) FROM lab_jobs WHERE status='queued'").query(Long.class).single(),
                limits.admission().maxQueued());
        ensureCapacity(db.sql("SELECT count(*) FROM lab_jobs WHERE created_at>now()-interval '1 day'")
                .query(Long.class).single(), limits.protection().globalOperationRecordsPerDay());
        ensureCapacity(db.sql("SELECT count(*) FROM lab_jobs WHERE owner_id=? AND created_at>now()-interval '1 day'")
                .param(owner).query(Long.class).single(), limits.protection().ownerOperationRecordsPerDay());
        long latest = db.sql("SELECT count(*) FROM lab_jobs WHERE owner_id=? AND kind=? AND created_at>now()-interval '1 minute'")
                .params(owner, action).query(Long.class).single();
        if (latest >= perMinute) throw new LessonProblem(HttpStatus.TOO_MANY_REQUESTS, "rate_limited",
                "Слишком много действий, повторите позже", List.of());
    }

    private static void ensureCapacity(long current, long cap) {
        if (current >= cap) throw exhausted();
    }

    private static LessonProblem exhausted() {
        return new LessonProblem(HttpStatus.TOO_MANY_REQUESTS, "capacity_exhausted", "Доступные слоты заняты", List.of());
    }

    private void reserveExecution(UUID owner, int requestedMs) {
        var usage = db.sql("""
                SELECT COALESCE(SUM(cost) FILTER (WHERE owner_id=?),0), COALESCE(SUM(cost),0)
                FROM (
                    SELECT owner_id,
                      CASE WHEN status IN ('queued','running','outcome_unknown') THEN execution_budget_ms
                      WHEN started_at IS NULL OR stopped_at IS NULL THEN 0
                      ELSE GREATEST(0,LEAST(execution_budget_ms,1000*extract(epoch FROM stopped_at-started_at)))::bigint
                      END AS cost
                    FROM lab_jobs WHERE created_at>now()-interval '1 hour'
                ) history
                """).param(owner).query((row, index) -> new BudgetUsage(row.getLong(1), row.getLong(2))).single();
        if (usage.ownerMs() + requestedMs > 1000L * limits.protection().ownerExecutionSecondsPerHour()
                || usage.globalMs() + requestedMs > 1000L * limits.protection().globalExecutionSecondsPerHour()) {
            throw new LessonProblem(HttpStatus.TOO_MANY_REQUESTS, "resource_budget_exhausted",
                    "Исчерпан часовой бюджет лабораторий", List.of());
        }
    }

    private Operation enqueue(UUID owner, Session session, String action, boolean mayWrite, JsonNode payload, int budget) {
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO lab_jobs(id,session_id,owner_id,session_epoch,resource_epoch,kind,may_write,payload,
                   status,queue_deadline,execution_budget_ms)
                VALUES (?,?,?,?,?,?,?,CAST(? AS jsonb),'queued',now()+? * interval '1 millisecond',?)
                """).params(id, session.id(), owner, session.epoch(), session.resourceEpoch(), action, mayWrite,
                        encode(payload, limits.protection().maxJobPayloadBytes()), limits.admission().queueTimeoutMs(), budget).update();
        return getOperation(owner, id);
    }

    private void requestStop(UUID session, String reason) {
        db.sql("""
                UPDATE lab_jobs SET status='cancelled',stop_reason=?,stop_confirmed=true,stopped_at=now()
                WHERE session_id=? AND status='queued' AND kind NOT IN ('close','expire')
                """).params(reason, session).update();
        db.sql("UPDATE lab_jobs SET stop_reason=COALESCE(stop_reason,?) WHERE session_id=? AND status='running'")
                .params(reason, session).update();
    }

    private void cancelQueuedWork(UUID session) {
        db.sql("""
                UPDATE lab_jobs SET status='cancelled',stop_reason='session_recovery',stop_confirmed=true,stopped_at=now()
                WHERE session_id=? AND status='queued' AND kind IN ('execute','check')
                """).param(session).update();
    }

    private void expireUnstarted(LabSettings.Kind kind) {
        db.sql("""
                UPDATE lab_jobs j SET status='timed_out',stop_reason='queue_deadline',stop_confirmed=true,stopped_at=now()
                FROM lab_sessions s WHERE s.id=j.session_id AND s.kind=? AND j.status='queued'
                    AND j.kind NOT IN ('close','expire') AND j.queue_deadline<=now()
                """).param(kind.key()).update();
        db.sql("""
                UPDATE lab_sessions s SET status=CASE WHEN s.status='creating' THEN 'failed' ELSE 'needs_recovery' END,
                    version=version+1 WHERE s.kind=? AND s.status IN ('creating','resetting')
                    AND NOT EXISTS (SELECT 1 FROM lab_jobs j WHERE j.session_id=s.id AND j.status IN ('queued','running'))
                """).param(kind.key()).update();
    }

    private void queueExpiredSessions(LabSettings.Kind kind, long epoch) {
        db.sql("""
                UPDATE lab_sessions SET status='expired',version=version+1
                WHERE kind=? AND resource_epoch<? AND status='needs_recovery' AND idle_until<=now()
                """).params(kind.key(), epoch).update();
        var expiring = db.sql("""
                UPDATE lab_sessions s SET status='stopping',version=version+1
                WHERE s.kind=? AND s.resource_epoch=? AND s.status IN ('ready','needs_recovery') AND s.idle_until<=now()
                    AND NOT EXISTS (SELECT 1 FROM lab_jobs j WHERE j.session_id=s.id AND j.status='running')
                RETURNING s.*
                """).params(kind.key(), epoch).query((r, i) -> new Expiring(r.getObject("owner_id", UUID.class), session(r, i))).list();
        for (var entry : expiring) {
            requestStop(entry.session().id(), "session_expired");
            enqueue(entry.owner(), entry.session(), "expire", true, null, limits.sessions().provisionTimeoutMs());
        }
    }

    private boolean allowedToClaim(LabSettings.Kind kind, String action) {
        boolean check = action.equals("check") || action.equals("rest_preflight");
        if (check && running(null, true) >= limits.admission().runningCheckOperations()) return false;
        if (!check && running(null, false) >= limits.admission().runningLearningOperations()) return false;
        if (kind == LabSettings.Kind.SQL) {
            return running(kind, check) < (check ? limits.admission().sqlRunningCheckOperations()
                    : limits.admission().sqlRunningLearningOperations());
        }
        return !check || running(kind, true) < limits.admission().restCheckWorkspaces();
    }

    private long running(LabSettings.Kind kind, Boolean check) {
        return db.sql("""
                SELECT count(*) FROM lab_jobs j JOIN lab_sessions s ON s.id=j.session_id
                WHERE j.status='running' AND (CAST(? AS text) IS NULL OR s.kind=?)
                    AND (CAST(? AS boolean) IS NULL OR (j.kind IN ('check','rest_preflight'))=?)
                """).params(kind == null ? null : kind.key(), kind == null ? null : kind.key(), check, check)
                .query(Long.class).single();
    }

    private Session session(ResultSet r, int index) throws SQLException {
        return new Session(r.getObject("id", UUID.class), r.getString("kind"), r.getString("status"), r.getLong("epoch"),
                r.getLong("resource_epoch"), r.getLong("version"), time(r, "idle_until"), time(r, "absolute_until"),
                r.getObject("last_accepted_operation_id", UUID.class));
    }

    private Operation operation(ResultSet r, int index) throws SQLException {
        UUID id = r.getObject("id", UUID.class);
        return new Operation(id, r.getObject("session_id", UUID.class), r.getLong("session_epoch"), r.getString("kind"),
                r.getString("status"), "/api/labs/operations/" + id, time(r, "started_at"), time(r, "execution_deadline"),
                r.getString("stop_reason"), r.getBoolean("stop_confirmed"), time(r, "stopped_at"), node(r.getString("result_text")));
    }

    private JsonNode node(String value) { return value == null ? null : json.read(value, JsonNode.class); }
    private String encode(JsonNode value, int maxBytes) {
        if (value == null) return null;
        String encoded = json.write(value);
        if (encoded.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new LessonProblem(HttpStatus.PAYLOAD_TOO_LARGE, "payload_too_large",
                    "Превышен лимит данных операции", List.of());
        }
        return encoded;
    }
    private static Instant time(ResultSet r, String column) throws SQLException {
        Timestamp value = r.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
    private static LabSettings.Kind kind(String kind) { return LabSettings.Kind.valueOf(kind.toUpperCase(java.util.Locale.ROOT)); }
    private static void requireEpoch(Session session, long expected) {
        if (session.epoch() != expected) throw staleEpoch();
    }
    private static LessonProblem staleEpoch() { return LessonProblem.conflict("epoch_conflict", "Поколение среды изменилось"); }

    private record Candidate(UUID id, UUID session, long epoch, long resourceEpoch, String action, UUID activity, String purpose) { }
    private record Expiring(UUID owner, Session session) { }
    private record BudgetUsage(long ownerMs, long globalMs) { }
    private record Resource(long epoch, boolean online, boolean invalidated, Instant heartbeat) {
        boolean fresh(int period) {
            return online && !invalidated && heartbeat != null && heartbeat.plusMillis(period * 4L).isAfter(Instant.now());
        }
    }
}
