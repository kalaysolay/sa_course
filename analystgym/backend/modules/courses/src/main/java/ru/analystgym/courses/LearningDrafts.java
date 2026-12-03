package ru.analystgym.courses;

import static ru.analystgym.content.LessonDocuments.keys;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.QuizActivities;
import ru.analystgym.content.QuizAnswers;
import ru.analystgym.content.RestDefinition;
import ru.analystgym.content.RestExercises;

/** Черновик ответа, доступный владельцу на любом устройстве. */
@Service
public class LearningDrafts {
    private final JdbcClient db;
    private final CourseCommands json;
    private final LearningRuns runs;
    private final QuizActivities quizzes;
    private final QuizAnswers answers;
    private final RestDefinition rest;
    private final RestExercises exercises;

    public LearningDrafts(JdbcClient db, CourseCommands json, LearningRuns runs, QuizActivities quizzes, QuizAnswers answers,
                          RestDefinition rest, RestExercises exercises) {
        this.db = db;
        this.json = json;
        this.runs = runs;
        this.quizzes = quizzes;
        this.answers = answers;
        this.rest = rest;
        this.exercises = exercises;
    }

    /** Нулевая версия означает отсутствие сохранённой записи. */
    public record Draft(long version, JsonNode payload, Instant updatedAt) { }

    /** Читает черновик ученика или выдаёт пустой документ начальной версии. */
    public Draft get(UUID owner, UUID run, UUID placement) {
        return get(owner, run, placement, null);
    }

    /** Каждый видимый HTTP-блок сохраняется независимо, но использует общую учебную среду. */
    public Draft get(UUID owner, UUID run, UUID placement, String stepId) {
        var context = draftContext(owner, run, placement);
        var key = requestKey(context, stepId);
        return db.sql("""
                SELECT version,payload::text,updated_at FROM learning_drafts
                WHERE run_id=? AND lesson_revision_id=? AND placement_id=? AND request_key=?
                """).params(run, context.lesson().revisionId(), placement, key).query(this::map)
                .optional().orElseGet(() -> new Draft(0, json.read(
                        "quiz".equals(context.block().type()) ? "{\"answers\":[]}" : "{}", JsonNode.class), null));
    }

    /** Атомарно записывает только новую версию черновика. */
    @Transactional
    public Draft save(UUID owner, UUID run, UUID placement, long expected, JsonNode payload) {
        return save(owner, run, placement, expected, payload, null);
    }

    /** Проверяет принадлежность открытого запроса перед сохранением его собственной версии. */
    @Transactional
    public Draft save(UUID owner, UUID run, UUID placement, long expected, JsonNode payload, String stepId) {
        var context = draftContext(owner, run, placement);
        var key = requestKey(context, stepId);
        if ("quiz".equals(context.block().type())) {
            keys(payload, "payload", "answers");
            answers.draft(payload.get("answers"), quizzes.getRevision(context.block().activityRevisionId()).publicQuiz());
        } else {
            keys(payload, "payload", "request", "stepId");
            var config = exercises.revision(context.block().activityRevisionId()).authorConfig();
            if (payload.path("request").has("auth")) throw LessonProblem.invalid("payload.request.auth", "Уберите данные авторизации");
            rest.requireStep(payload.get("stepId"), config);
            if (stepId != null && !stepId.equals(payload.path("stepId").asText())) {
                throw LessonProblem.invalid("payload.stepId", "Ответ относится к другому HTTP-блоку");
            }
            rest.draftRequest(payload.get("request"));
        }
        UUID revision = context.lesson().revisionId();
        var update = expected == 0
                ? db.sql("""
                        INSERT INTO learning_drafts(run_id,lesson_revision_id,placement_id,request_key,version,payload)
                        VALUES (?,?,?,?,1,CAST(? AS jsonb)) ON CONFLICT DO NOTHING
                        RETURNING version,payload::text,updated_at
                        """).params(run, revision, placement, key, json.write(payload))
                : db.sql("""
                        UPDATE learning_drafts SET version=version+1,payload=CAST(? AS jsonb),updated_at=now()
                        WHERE run_id=? AND lesson_revision_id=? AND placement_id=? AND request_key=? AND version=?
                        RETURNING version,payload::text,updated_at
                        """).params(json.write(payload), run, revision, placement, key, expected);
        return update.query(this::map).optional().orElseThrow(() -> LessonProblem.conflict("version_conflict",
                "Черновик изменился на другом устройстве. Загрузите актуальную версию"));
    }

    private LearningRuns.Context draftContext(UUID owner, UUID run, UUID placement) {
        var context = runs.context(owner, run, placement, false);
        if (!java.util.Set.of("quiz", "lab.rest").contains(context.block().type())) throw LessonProblem.missing();
        return context;
    }

    private String requestKey(LearningRuns.Context context, String stepId) {
        if (stepId == null) return "";
        if (!"lab.rest".equals(context.block().type())) throw LessonProblem.invalid("stepId", "HTTP-блок недоступен");
        rest.requireStep(com.fasterxml.jackson.databind.node.TextNode.valueOf(stepId), exercises.revision(context.block().activityRevisionId()).authorConfig());
        return stepId;
    }

    private Draft map(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Draft(row.getLong(1), json.read(row.getString(2), JsonNode.class), row.getTimestamp(3).toInstant());
    }

}
