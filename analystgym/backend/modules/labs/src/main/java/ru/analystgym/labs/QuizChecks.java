package ru.analystgym.labs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.annotation.JsonProperty;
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
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.LearningRuns;

/** Сохраняет результат проверки и событие для обновления прогресса атомарно. */
@Service
public class QuizChecks {
    private final JdbcClient db;
    private final QuizActivities quizzes;
    private final QuizGrader grader;
    private final LearningRuns runs;
    private final CourseCommands json;
    private final QuizHistoryRetention retention;
    private final int checksPerMinute;

    public QuizChecks(JdbcClient db, QuizActivities quizzes, QuizGrader grader, LearningRuns runs, CourseCommands json,
                      QuizHistoryRetention retention,
                      @Value("${content.quizzes.checks-per-minute:30}") int checksPerMinute) {
        if (checksPerMinute < 1) throw new IllegalArgumentException("Квота тестов должна быть больше нуля");
        this.db = db;
        this.quizzes = quizzes;
        this.grader = grader;
        this.runs = runs;
        this.json = json;
        this.retention = retention;
        this.checksPerMinute = checksPerMinute;
    }

    /** Проверка в текущем прохождении и её учебная обратная связь. */
    public record Check(UUID id, String outcome, QuizGrader.Result result, Instant createdAt, String progressStatus,
                        Instant detailsAvailableUntil) {
        /** Идентификатор для протокола принятия и опроса проверки. */
        @JsonProperty("checkId")
        public UUID checkId() { return id; }

        /** Маршрут результата, доступного только владельцу. */
        @JsonProperty("statusUrl")
        public String statusUrl() { return "/api/learning/checks/" + id; }
    }

    /** Проверяет точную закреплённую редакцию после проверки прав и технической квоты. */
    @Transactional
    public UUID check(UUID owner, UUID run, UUID placement, JsonNode answers) {
        var context = runs.context(owner, run, placement, true);
        var block = context.block();
        if (!"quiz".equals(block.type())) throw LessonProblem.missing();
        verifyQuota(owner);
        var quiz = quizzes.getRevision(block.activityRevisionId());
        var result = grader.grade(quiz.authorConfig(), grader.answers(answers));
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO learning_activity_checks(id,run_id,lesson_revision_id,placement_id,activity_revision_id,
                    outcome,submitted,result)
                VALUES (?,?,?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb))
                """).params(id, run, context.lesson().revisionId(), placement, quiz.id(), result.outcome(),
                        json.write(answers), json.write(result)).update();
        db.sql("""
                INSERT INTO learning_completion_outbox(check_id,run_id,placement_id,outcome,occurred_at)
                SELECT id,run_id,placement_id,outcome,created_at FROM learning_activity_checks WHERE id=?
                """).param(id).update();
        return id;
    }

    /** Возвращает проверку только её владельцу. */
    public Check get(UUID owner, UUID id) {
        return db.sql("""
                SELECT c.id,c.outcome,c.result::text,c.created_at,o.delivered_at IS NOT NULL
                FROM learning_activity_checks c JOIN learning_runs r ON r.id=c.run_id
                JOIN lesson_activity_revisions a ON a.id=c.activity_revision_id AND a.kind='quiz'
                JOIN learning_completion_outbox o ON o.check_id=c.id WHERE c.id=? AND r.owner_id=?
                """).params(id, owner).query(this::row).optional().orElseThrow(LessonProblem::missing);
    }

    /** История проверок в закреплённом контексте. */
    public List<Check> history(UUID owner, UUID run, UUID placement, int offset, int limit) {
        runs.owned(owner, run);
        return db.sql("""
                SELECT c.id,c.outcome,c.result::text,c.created_at,o.delivered_at IS NOT NULL
                FROM learning_activity_checks c JOIN learning_completion_outbox o ON o.check_id=c.id
                JOIN lesson_activity_revisions a ON a.id=c.activity_revision_id AND a.kind='quiz'
                WHERE c.run_id=? AND c.placement_id=? ORDER BY c.created_at DESC,c.id LIMIT ? OFFSET ?
                """).params(run, placement, limit, offset).query(this::row).list();
    }

    private void verifyQuota(UUID owner) {
        // Блокировка отдельной записи сериализует проверку квоты между всеми курсами ученика.
        db.sql("INSERT INTO learning_check_actors(owner_id) VALUES (?) ON CONFLICT DO NOTHING").param(owner).update();
        db.sql("SELECT owner_id FROM learning_check_actors WHERE owner_id=? FOR UPDATE").param(owner).query(UUID.class).single();
        long count = db.sql("""
                SELECT count(*) FROM learning_activity_checks c JOIN learning_runs r ON r.id=c.run_id
                WHERE r.owner_id=? AND c.created_at>now()-interval '1 minute'
                """).param(owner).query(Long.class).single();
        if (count >= checksPerMinute) {
            throw new LessonProblem(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", "Повторите проверку через минуту", List.of());
        }
    }

    private Check row(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        Instant created = row.getTimestamp(4).toInstant();
        Instant until = retention.until(created);
        String result = until.isAfter(Instant.now()) ? row.getString(3) : null;
        return new Check(row.getObject(1, UUID.class), row.getString(2),
                result == null ? null : json.read(result, QuizGrader.Result.class), created,
                row.getBoolean(5) ? "applied" : "pending", until);
    }
}
