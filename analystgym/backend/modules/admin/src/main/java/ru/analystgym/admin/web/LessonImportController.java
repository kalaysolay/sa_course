package ru.analystgym.admin.web;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.string;
import static ru.analystgym.identity.security.Roles.METHODIST;
import static ru.analystgym.identity.security.Roles.SUPERADMIN;
import static ru.analystgym.identity.security.Roles.require;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.analystgym.admin.service.AdminAudit;
import ru.analystgym.content.LessonDocuments;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.CourseDrafts;
import ru.analystgym.identity.repo.UserRepository;

/** Импортирует переданный Markdown в черновик, сохраняя ответы в закрытой авторской записи. */
@RestController
@RequestMapping("/api/admin/courses/{course}/lessons/{lesson}/import")
public class LessonImportController {
    private final CourseDrafts drafts;
    private final LessonDocuments documents;
    private final CourseCommands commands;
    private final UserRepository users;
    private final AdminAudit audit;
    private final JdbcClient db;
    private final ObjectMapper json;
    private final int maxTextChars;

    public LessonImportController(CourseDrafts drafts, LessonDocuments documents, CourseCommands commands,
                                  UserRepository users, AdminAudit audit, JdbcClient db, ObjectMapper json,
                                  @Value("${content.lessons.max-text-chars:50000}") int maxTextChars) {
        this.drafts = drafts;
        this.documents = documents;
        this.commands = commands;
        this.users = users;
        this.audit = audit;
        this.db = db;
        this.json = json;
        this.maxTextChars = maxTextChars;
    }

    /** Добавляет учебные блоки к текущему документу и при наличии заменяет закрытые ответы. */
    @PostMapping
    public ResponseEntity<JsonNode> importMarkdown(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                                                   @PathVariable UUID lesson, @RequestHeader("Idempotency-Key") UUID key,
                                                   @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "import", "expectedVersion", "lectureMarkdown", "exercisesMarkdown", "answersMarkdown");
        JsonNode version = body.path("expectedVersion");
        if (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0) {
            throw LessonProblem.invalid("expectedVersion", "Укажите версию черновика курса");
        }
        String lecture = markdown(body, "lectureMarkdown");
        String exercises = markdown(body, "exercisesMarkdown");
        String answers = markdown(body, "answersMarkdown");
        if (lecture == null && exercises == null && answers == null) {
            throw LessonProblem.invalid("import", "Добавьте лекцию, упражнения или ответы");
        }
        var receipt = commands.once(actor, "lesson:import:" + course + ":" + lesson, key, body, () -> {
            // Блокировка удерживает текущий документ и ответы до конца транзакции импорта.
            drafts.lock(course, version.longValue());
            JsonNode previous = json.valueToTree(drafts.pinnedLesson(course, lesson).document());
            var merged = (ArrayNode) previous.get("blocks");
            append(merged, "lecture", lecture);
            append(merged, "materials", exercises);
            var saved = drafts.saveDocument(course, version.longValue(), documents.parse(lesson, previous));
            if (answers != null) {
                db.sql("""
                        INSERT INTO lesson_draft_answers(lesson_id,markdown) VALUES (?,?)
                        ON CONFLICT (lesson_id) DO UPDATE SET markdown=excluded.markdown
                        """).params(lesson, answers).update();
            }
            audit.record(actor, "lesson.import", lesson.toString());
            return new Receipt(saved.version());
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(receipt);
    }

    /** Читает закрытую заметку действующего черновика после проверки авторской роли. */
    @GetMapping("/answers")
    public ResponseEntity<Answers> answers(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                                           @PathVariable UUID lesson) {
        editor(actor);
        String markdown = db.sql("""
                SELECT a.markdown FROM lesson_program_entries e LEFT JOIN lesson_draft_answers a ON a.lesson_id=e.id
                WHERE e.course_id=? AND e.id=?
                """).params(course, lesson).query((row, index) -> new Answers(row.getString(1))).optional()
                .orElseThrow(LessonProblem::missing).markdown();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Answers(markdown));
    }

    /** Подтверждает применённую версию без дублирования импортированного текста. */
    public record Receipt(long version) { }

    /** Закрытые авторские ответы, null если ответы ещё не импортировались. */
    public record Answers(String markdown) { }

    private String markdown(JsonNode body, String key) {
        return body.has(key) ? string(body.get(key), key, maxTextChars) : null;
    }

    private static void append(ArrayNode blocks, String section, String markdown) {
        if (markdown == null) return;
        blocks.addObject().put("id", UUID.randomUUID().toString()).put("type", "text").put("section", section)
                .putObject("content").put("format", "markdown").put("source", markdown);
    }

    private void editor(UUID actor) {
        require(actor == null ? null : users.findById(actor).orElse(null), METHODIST, SUPERADMIN);
    }
}
