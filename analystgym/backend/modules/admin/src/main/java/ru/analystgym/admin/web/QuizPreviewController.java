package ru.analystgym.admin.web;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.identity.security.Roles.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.analystgym.content.LessonDocument;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.QuizActivities;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.LearningFeatures;
import ru.analystgym.identity.repo.UserRepository;
import ru.analystgym.labs.QuizGrader;

/** Проверяет настоящий тест в редакционном снимке без ученического прогресса. */
@RestController
@RequestMapping("/api/admin/previews/{preview}")
public class QuizPreviewController {
    private final JdbcClient db;
    private final UserRepository users;
    private final CourseCommands commands;
    private final LearningFeatures features;
    private final QuizActivities quizzes;
    private final QuizGrader grader;
    private final int checksPerMinute;

    public QuizPreviewController(JdbcClient db, UserRepository users, CourseCommands commands, LearningFeatures features,
                                 QuizActivities quizzes, QuizGrader grader,
                                 @Value("${content.quizzes.checks-per-minute:30}") int checksPerMinute) {
        this.db = db;
        this.users = users;
        this.commands = commands;
        this.features = features;
        this.quizzes = quizzes;
        this.grader = grader;
        this.checksPerMinute = checksPerMinute;
    }

    /** Результат владельца предпросмотра или краткий результат для рецензента. */
    public record PreviewCheck(UUID id, UUID checkId, String statusUrl, String outcome, QuizGrader.Result result,
                               String progressStatus) { }

    /** Выполняет сдачу в редакционном контексте текущего автора. */
    @PostMapping("/blocks/{placement}/checks")
    public ResponseEntity<JsonNode> check(@AuthenticationPrincipal UUID actor, @PathVariable UUID preview,
                                          @PathVariable UUID placement, @RequestHeader("Idempotency-Key") UUID key,
                                          @RequestBody JsonNode body) {
        require(users.findById(actor).orElse(null), METHODIST, SUPERADMIN);
        features.requireEnabled();
        keys(body, "check", "answers");
        document(actor, preview);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(
                commands.once(actor, "preview:" + preview + ":quiz:" + placement, key, body, () ->
                        grade(actor, preview, placement, body.get("answers"))));
    }

    /** Рецензент видит исход, а полную обратную связь получает автор снимка. */
    @GetMapping("/checks/{check}")
    public ResponseEntity<PreviewCheck> get(@AuthenticationPrincipal UUID actor, @PathVariable UUID preview, @PathVariable UUID check) {
        var user = users.findById(actor).orElse(null);
        require(user, METHODIST, REVIEWER, SUPERADMIN);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(db.sql("""
                SELECT c.outcome,c.result::text,p.owner_id FROM lesson_preview_checks c
                JOIN lesson_author_previews p ON p.id=c.preview_id WHERE c.preview_id=? AND c.id=?
                """).params(preview, check).query((r, i) -> {
                    var feedback = actor.equals(r.getObject(3, UUID.class)) && !REVIEWER.equals(user.getRole())
                            ? commands.read(r.getString(2), QuizGrader.Result.class) : null;
                    return view(preview, check, r.getString(1), feedback);
                }).optional().orElseThrow(LessonProblem::missing));
    }

    private PreviewCheck grade(UUID actor, UUID preview, UUID placement, JsonNode answers) {
        db.sql("SELECT id FROM lesson_author_previews WHERE id=? AND owner_id=? FOR UPDATE").params(preview, actor)
                .query(UUID.class).optional().orElseThrow(LessonProblem::missing);
        long recent = db.sql("""
                SELECT count(*) FROM lesson_preview_checks WHERE preview_id=? AND created_at>now()-interval '1 minute'
                """).param(preview).query(Long.class).single();
        if (recent >= checksPerMinute) {
            throw new LessonProblem(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", "Повторите проверку через минуту", List.of());
        }
        var block = document(actor, preview).blocks().stream()
                .filter(item -> item.id().equals(placement) && item.type().equals("quiz")).findFirst().orElseThrow(LessonProblem::missing);
        var quiz = quizzes.getRevision(block.activityRevisionId());
        var result = grader.grade(quiz.authorConfig(), grader.answers(answers));
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_preview_checks(id,preview_id,placement_id,activity_revision_id,outcome,result)
                VALUES (?,?,?,?,?,CAST(? AS jsonb))
                """).params(id, preview, placement, quiz.id(), result.outcome(), commands.write(result)).update();
        return view(preview, id, result.outcome(), result);
    }

    private LessonDocument document(UUID actor, UUID preview) {
        return db.sql("""
                SELECT d.document::text FROM lesson_author_previews p JOIN lesson_documents d ON d.id=p.document_revision_id
                WHERE p.id=? AND p.owner_id=?
                """).params(preview, actor).query(String.class).optional()
                .map(value -> commands.read(value, LessonDocument.class)).orElseThrow(LessonProblem::missing);
    }

    private static PreviewCheck view(UUID preview, UUID id, String outcome, QuizGrader.Result result) {
        return new PreviewCheck(id, id, "/api/admin/previews/" + preview + "/checks/" + id, outcome, result, "not_applicable");
    }
}
