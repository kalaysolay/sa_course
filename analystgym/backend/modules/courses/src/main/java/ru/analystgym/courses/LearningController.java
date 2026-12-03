package ru.analystgym.courses;

import static ru.analystgym.content.LessonDocuments.keys;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.analystgym.content.LessonDocuments;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.PublicLessonDocument;
import ru.analystgym.identity.repo.UserRepository;

/** HTTP-граница для прохождений, прогресса и черновиков ученика. */
@RestController
@RequestMapping("/api")
public class LearningController {
    private final UserRepository users;
    private final LearningFeatures feature;
    private final LearningRuns runs;
    private final LearningDrafts drafts;
    private final CourseCommands commands;
    private final CourseReleases releases;
    private final LessonDocuments documents;

    public LearningController(UserRepository users, LearningFeatures feature, LearningRuns runs, LearningDrafts drafts,
                              CourseCommands commands, CourseReleases releases, LessonDocuments documents) {
        this.users = users;
        this.feature = feature;
        this.runs = runs;
        this.drafts = drafts;
        this.commands = commands;
        this.releases = releases;
        this.documents = documents;
    }

    /** Открывает или продолжает прохождение опубликованного курса. */
    @PostMapping("/courses/{course}/enrollments")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode enroll(@AuthenticationPrincipal UUID owner, @PathVariable String course,
                           @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        learner(owner);
        feature.requireEnabled();
        keys(body, "enrollment");
        UUID courseId = releases.courseId(course);
        return commands.once(owner, "course:" + courseId + ":enroll", key, body, () -> runs.enroll(owner, courseId.toString()));
    }

    /** Добровольно начинает другую редакцию курса, сохраняя старую. */
    @PostMapping("/learning/runs/{run}/repeat")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode repeat(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
                           @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        learner(owner);
        feature.requireEnabled();
        keys(body, "repeat", "expectedRunVersion");
        return commands.once(owner, "run:" + run + ":repeat", key, body, () ->
                runs.repeat(owner, run, version(body, "expectedRunVersion")));
    }

    /** Возвращает закреплённую программу и рассчитанный прогресс владельца. */
    @GetMapping("/learning/runs/{run}")
    public ResponseEntity<LearningRuns.RunView> run(@AuthenticationPrincipal UUID owner, @PathVariable UUID run) {
        learner(owner);
        return privateView(runs.view(owner, run));
    }

    /** Безопасное представление урока одного прохождения. */
    public record LessonView(String title, PublicLessonDocument document, boolean readAcknowledged, boolean completed,
                             List<LearningRuns.PlacementStatus> placements) { }

    /** Выдаёт документ из закреплённого релиза без ответов. */
    @GetMapping("/learning/runs/{run}/lessons/{lesson}")
    public ResponseEntity<LessonView> lesson(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
                                             @PathVariable UUID lesson) {
        learner(owner);
        var progress = runs.lesson(owner, run, lesson);
        return privateView(new LessonView(progress.lesson().lesson().title(), documents.publicView(progress.lesson().document()),
                progress.readAcknowledged(), progress.completed(), progress.placements()));
    }

    /** Устанавливает явную отметку прочтения. */
    @PutMapping("/learning/runs/{run}/lessons/{lesson}/read")
    public ResponseEntity<LearningRuns.LessonStatus> read(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
                                                          @PathVariable UUID lesson, @RequestBody JsonNode body) {
        learner(owner);
        keys(body, "read", "readAcknowledged");
        if (!body.path("readAcknowledged").isBoolean()) {
            throw LessonProblem.invalid("readAcknowledged", "Ожидается логическое значение");
        }
        return privateView(runs.acknowledge(owner, run, lesson, body.get("readAcknowledged").booleanValue()));
    }

    /** Загружает сохранённое решение в том же контексте релиза. */
    @GetMapping("/learning/runs/{run}/blocks/{placement}/draft")
    public ResponseEntity<LearningDrafts.Draft> draft(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
                                                       @PathVariable UUID placement, @RequestParam(required=false) String stepId) {
        learner(owner);
        return privateView(drafts.get(owner, run, placement, stepId));
    }

    /** Фиксирует черновик, если другая вкладка его не изменила. */
    @PutMapping("/learning/runs/{run}/blocks/{placement}/draft")
    public ResponseEntity<LearningDrafts.Draft> draft(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
                                                       @PathVariable UUID placement, @RequestBody JsonNode body,
                                                       @RequestParam(required=false) String stepId) {
        learner(owner);
        keys(body, "draft", "expectedVersion", "payload");
        return privateView(drafts.save(owner, run, placement, version(body, "expectedVersion"), body.get("payload"), stepId));
    }

    private void learner(UUID owner) {
        if (owner == null || !users.existsById(owner)) throw LessonProblem.missing();
    }

    private static long version(JsonNode body, String field) {
        var version = body.path(field);
        if (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0) {
            throw LessonProblem.invalid(field, "Ожидается неотрицательная целая версия");
        }
        return version.longValue();
    }

    private static <T> ResponseEntity<T> privateView(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
