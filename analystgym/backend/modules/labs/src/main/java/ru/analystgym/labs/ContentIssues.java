package ru.analystgym.labs;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.QuizActivities;
import ru.analystgym.content.QuizAnswers;
import ru.analystgym.content.QuizDefinition.Option;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.LearningRuns;

/** Обращения о содержании привязаны к закреплённой редакции и явно выбранному ответу ученика. */
@Service
public class ContentIssues {
    private final JdbcClient db;
    private final LearningRuns runs;
    private final QuizActivities quizzes;
    private final QuizAnswers answers;
    private final CourseCommands json;
    private final ObjectMapper mapper;
    private final int perDay;

    /** Подключает репозитории контекста и дневную квоту обращений. */
    public ContentIssues(JdbcClient db, LearningRuns runs, QuizActivities quizzes, QuizAnswers answers,
                         CourseCommands json, ObjectMapper mapper,
                         @Value("${content.issues.per-user-per-day:5}") int perDay) {
        if (perDay < 1) throw new IllegalArgumentException("Квота обращений должна быть больше нуля");
        this.db = db;
        this.runs = runs;
        this.quizzes = quizzes;
        this.answers = answers;
        this.json = json;
        this.mapper = mapper;
        this.perDay = perDay;
    }

    /** Подтверждение отправки без дублирования личных данных в квитанции команды. */
    public record Receipt(UUID id, String status) { }

    /** Приложенный ответ содержит только текст вопроса и отмеченные варианты. */
    public record SelectedAnswer(String question, List<String> choices) { }

    /** Вид редактора без идентификатора аккаунта и без истории неприложенных проверок. */
    public record Issue(UUID id, UUID releaseId, UUID lessonId, UUID lessonRevisionId, UUID placementId,
                        UUID activityRevisionId, UUID checkId, String message, List<SelectedAnswer> attachedSolution,
                        String status, long version, Instant createdAt, Instant resolvedAt, String resolution) { }

    /** Находит точные ссылки перед сохранением и сериализует приём в пределах квоты ученика. */
    @Transactional
    public Receipt create(UUID owner, UUID run, UUID placement, UUID check, String message, boolean shareSolution) {
        var context = runs.context(owner, run, placement, false);
        UUID revision = context.lesson().revisionId();
        UUID activity = context.block().activityRevisionId();
        verifyQuota(owner);
        JsonNode submitted = check == null ? null : check(run, placement, revision, activity, check, shareSolution);
        List<SelectedAnswer> solution = shareSolution ? attachment(context, run, placement, check, submitted) : null;
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO learning_content_issues(id,reporter_id,run_id,release_id,lesson_id,lesson_revision_id,
                    placement_id,activity_revision_id,check_id,message,attached_solution)
                VALUES (?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb))
                """).params(id, owner, run, context.run().releaseId(), context.lesson().lesson().id(), revision,
                        placement, activity, check, message, solution == null ? null : json.write(solution)).update();
        return new Receipt(id, "new");
    }

    /** Выдаёт редактору ограниченную страницу. */
    public List<Issue> list(String status, int offset, int limit) {
        return db.sql("""
                SELECT * FROM learning_content_issues WHERE status=? ORDER BY created_at DESC,id LIMIT ? OFFSET ?
                """).params(status, limit, offset).query(this::row).list();
    }

    /** Закрывает обращение по ожидаемой версии и сохраняет решение редактора. */
    @Transactional
    public Issue resolve(UUID actor, UUID id, long version, String resolution) {
        var updated = db.sql("""
                UPDATE learning_content_issues SET status='resolved',version=version+1,resolved_at=now(),
                    resolved_by=?,resolution=? WHERE id=? AND version=? AND status='new' RETURNING *
                """).params(actor, resolution, id, version).query(this::row).optional();
        if (updated.isPresent()) return updated.get();
        if (!db.sql("SELECT EXISTS (SELECT 1 FROM learning_content_issues WHERE id=?)").param(id)
                .query(Boolean.class).single()) throw LessonProblem.missing();
        throw LessonProblem.conflict("version_conflict", "Обращение уже изменено. Загрузите актуальную версию");
    }

    private void verifyQuota(UUID owner) {
        // Совместима с FK-блокировкой квитанции, а запросы одного владельца сериализует.
        db.sql("SELECT id FROM users WHERE id=? FOR NO KEY UPDATE").param(owner).query(UUID.class).optional()
                .orElseThrow(LessonProblem::missing);
        long count = db.sql("""
                SELECT count(*) FROM learning_content_issues WHERE reporter_id=? AND created_at>=date_trunc('day',now(),'UTC')
                """).param(owner).query(Long.class).single();
        if (count >= perDay) {
            throw new LessonProblem(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", "Дневной лимит сообщений исчерпан", List.of());
        }
    }

    private JsonNode check(UUID run, UUID placement, UUID lessonRevision, UUID activity, UUID check, boolean share) {
        String submitted = db.sql("""
                SELECT CASE WHEN ? THEN COALESCE(submitted::text,'null') ELSE 'null' END AS submitted
                FROM learning_activity_checks WHERE id=? AND run_id=? AND placement_id=? AND lesson_revision_id=?
                    AND activity_revision_id=?
                """).params(share, check, run, placement, lessonRevision, activity).query(String.class).optional()
                .orElseThrow(LessonProblem::missing);
        return json.read(submitted, JsonNode.class);
    }

    private List<SelectedAnswer> attachment(LearningRuns.Context context, UUID run, UUID placement, UUID check,
                                           JsonNode submitted) {
        if (!"quiz".equals(context.block().type())) {
            throw LessonProblem.invalid("shareSolution", "Для этого блока можно отправить только сообщение");
        }
        if (check == null) {
            submitted = db.sql("""
                    SELECT payload->'answers' FROM learning_drafts WHERE run_id=? AND lesson_revision_id=? AND placement_id=?
                    """).params(run, context.lesson().revisionId(), placement).query(String.class).optional()
                    .map(value -> json.read(value, JsonNode.class)).orElse(null);
        }
        if (submitted == null || !submitted.isArray()) {
            throw LessonProblem.invalid("shareSolution", "Сначала сохраните выбранные ответы");
        }
        var quiz = quizzes.getRevision(context.block().activityRevisionId()).publicQuiz();
        var selected = answers.draft(submitted, quiz);
        List<SelectedAnswer> result = quiz.questions().stream().filter(question -> selected.containsKey(question.id()))
            .map(question -> new SelectedAnswer(question.prompt(), question.options().stream()
                    .filter(option -> selected.get(question.id()).contains(option.id())).map(Option::text).toList()))
            .filter(answer -> !answer.choices().isEmpty()).toList();
        if (result.isEmpty()) throw LessonProblem.invalid("shareSolution", "Сначала сохраните выбранные ответы");
        return result;
    }

    private Issue row(ResultSet row, int index) throws SQLException {
        var resolved = row.getTimestamp("resolved_at");
        String shared = row.getString("attached_solution");
        List<SelectedAnswer> attachment = shared == null ? null :
                mapper.convertValue(json.read(shared, JsonNode.class), new TypeReference<List<SelectedAnswer>>() { });
        return new Issue(row.getObject("id", UUID.class), row.getObject("release_id", UUID.class),
                row.getObject("lesson_id", UUID.class), row.getObject("lesson_revision_id", UUID.class),
                row.getObject("placement_id", UUID.class), row.getObject("activity_revision_id", UUID.class),
                row.getObject("check_id", UUID.class), row.getString("message"), attachment, row.getString("status"),
                row.getLong("version"), row.getTimestamp("created_at").toInstant(),
                resolved == null ? null : resolved.toInstant(), row.getString("resolution"));
    }
}
