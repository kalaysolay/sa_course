package ru.analystgym.labs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import ru.analystgym.content.RestExercises;
import ru.analystgym.courses.CourseCommands;

/** Фиксирует оценку REST-проверки и событие прогресса в транзакции завершения lease. */
@Service
class RestLabResults {
    private final JdbcClient db;
    private final CourseCommands json;
    private final RestExercises exercises;
    private final RestRules rules;

    RestLabResults(JdbcClient db, CourseCommands json, RestExercises exercises, RestRules rules) {
        this.db = db;
        this.json = json;
        this.exercises = exercises;
        this.rules = rules;
    }

    void finish(UUID job, UUID session, String action, JsonNode result) {
        var context = db.sql("""
                SELECT s.activity_revision_id,s.context_id,s.lesson_revision_id,s.placement_id,s.purpose,
                    s.provision_payload::text,j.payload::text,j.session_epoch,j.sequence
                FROM lab_jobs j JOIN lab_sessions s ON s.id=j.session_id WHERE s.id=? AND j.id=?
                """).params(session, job).query((row, i) -> new Context(row.getObject(1, UUID.class),
                        row.getObject(2, UUID.class), row.getObject(3, UUID.class), row.getObject(4, UUID.class),
                        row.getString(5), read(row.getString(6)), read(row.getString(7)), row.getLong(8), row.getLong(9))).single();
        var revision = exercises.revision(context.revision());
        var config = revision.authorConfig();
        boolean preflight = action.equals("rest_preflight");
        var verdict = rules.technical();
        if (result != null && (preflight ? "rest_rehearsal" : "rest_snapshot").equals(result.path("kind").asText())) {
            var journal = preflight ? rehearsal(context.payload().path("actions"), result.path("journal"))
                    : operations(session, context.epoch(), context.sequence());
            if (journal != null) {
                verdict = rules.check(config.path("checks"), context.provision().path("fixture"), result.path("state"), journal);
            }
        }
        String body = json.write(verdict);
        db.sql("UPDATE lab_jobs SET result=CAST(? AS jsonb) WHERE id=?").params(body, job).update();
        if (preflight && verdict.outcome().equals("passed")) db.sql("""
                INSERT INTO lesson_rest_verifications(activity_revision_id,operation_id) VALUES (?,?)
                ON CONFLICT (activity_revision_id) DO NOTHING
                """).params(revision.id(), job).update();
        if (!preflight && context.purpose().equals("learner")) {
            db.sql("""
                    INSERT INTO learning_activity_checks(id,run_id,lesson_revision_id,placement_id,activity_revision_id,outcome,result)
                    VALUES (?,?,?,?,?,?,CAST(? AS jsonb))
                    """).params(job, context.runId(), context.lessonRevision(), context.placement(), revision.id(),
                            verdict.outcome(), body).update();
            db.sql("""
                    INSERT INTO learning_completion_outbox(check_id,run_id,placement_id,outcome,occurred_at)
                    SELECT id,run_id,placement_id,outcome,created_at FROM learning_activity_checks WHERE id=?
                    """).param(job).update();
        }
    }

    private static List<RestRules.Entry> rehearsal(JsonNode expected, JsonNode actual) {
        if (!expected.isArray() || !actual.isArray() || expected.isEmpty() || expected.size() != actual.size()) return null;
        var ids = new HashSet<UUID>();
        var entries = new ArrayList<RestRules.Entry>();
        for (int i = 0; i < expected.size(); i++) {
            var wanted = expected.get(i);
            var seen = actual.get(i);
            try {
                if (!ids.add(UUID.fromString(seen.path("operationId").asText()))
                        || !wanted.path("stepId").equals(seen.path("stepId"))
                        || !journalRequest(wanted.path("request")).equals(seen.path("request"))
                        || !"rest".equals(seen.path("response").path("kind").asText())) return null;
            } catch (IllegalArgumentException invalid) {
                return null;
            }
            entries.add(new RestRules.Entry(seen.path("stepId").asText(), seen.path("request"), seen.path("response")));
        }
        return entries;
    }

    private static JsonNode journalRequest(JsonNode staged) {
        // Шлюз оставляет в журнале медиа-тип и SHA-256, а байты эталона сравнивать не требуется.
        JsonNode copy = staged.deepCopy();
        if (copy.path("body") instanceof ObjectNode body) {
            body.remove("bytesBase64");
            if (body.path("file") instanceof ObjectNode file) file.remove("bytesBase64");
        }
        return copy;
    }

    private List<RestRules.Entry> operations(UUID session, long epoch, long behind) {
        return db.sql("""
                SELECT payload::text,result::text FROM lab_jobs
                WHERE session_id=? AND session_epoch=? AND sequence<? AND kind='execute' AND status='succeeded'
                    AND result->>'kind'='rest' AND payload IS NOT NULL ORDER BY sequence
                """).params(session, epoch, behind).query((row, i) -> {
                    var request = read(row.getString(1));
                    return new RestRules.Entry(request.path("stepId").asText(), request, read(row.getString(2)));
                }).list();
    }

    private JsonNode read(String value) {
        return value == null ? com.fasterxml.jackson.databind.node.MissingNode.getInstance() : json.read(value, JsonNode.class);
    }

    private record Context(UUID revision, UUID runId, UUID lessonRevision, UUID placement, String purpose,
                           JsonNode provision, JsonNode payload, long epoch, long sequence) { }
}
