package ru.analystgym.admin.web;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.uuid;
import static ru.analystgym.identity.security.Roles.METHODIST;
import static ru.analystgym.identity.security.Roles.SUPERADMIN;
import static ru.analystgym.identity.security.Roles.require;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.analystgym.admin.service.AdminAudit;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.QuizActivities;
import ru.analystgym.content.RestExercises;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.CourseDrafts;
import ru.analystgym.identity.repo.UserRepository;

/** Серверный редактор библиотеки тестов. */
@RestController
@RequestMapping("/api/admin/activities")
public class QuizAdminController {
    private final UserRepository users;
    private final QuizActivities quizzes;
    private final CourseCommands commands;
    private final AdminAudit audit;
    private final CourseDrafts drafts;
    private final RestExercises rest;
    private final int maxPageSize;

    /** Подключает редактирование, команды и аудит к общему каталогу авторов. */
    public QuizAdminController(UserRepository users, QuizActivities quizzes, CourseCommands commands, AdminAudit audit,
                               CourseDrafts drafts, RestExercises rest,
                               @Value("${content.lessons.max-page-size:100}") int maxPageSize) {
        this.users = users;
        this.quizzes = quizzes;
        this.commands = commands;
        this.audit = audit;
        this.drafts = drafts;
        this.rest = rest;
        this.maxPageSize = maxPageSize;
    }

    /** Возвращает доступную страницу библиотеки и последние закрепляемые ссылки. */
    @GetMapping
    public ResponseEntity<List<QuizActivities.Summary>> list(@AuthenticationPrincipal UUID actor,
                                                           @RequestParam(defaultValue = "quiz") String kind,
                                                           @RequestParam(defaultValue = "0") int offset,
                                                           @RequestParam(defaultValue = "50") int pageSize) {
        editor(actor);
        if (offset < 0 || pageSize < 1 || pageSize > maxPageSize) {
            throw LessonProblem.invalid("pageSize", "Проверьте параметры страницы");
        }
        if ("rest".equals(kind)) return privateView(rest.list(offset, pageSize));
        if (!"quiz".equals(kind)) throw LessonProblem.invalid("kind", "Укажите quiz или rest");
        return privateView(quizzes.list(offset, pageSize));
    }

    /** Создаёт черновик с нуля либо на основе конкретной редакции. */
    @PostMapping
    public ResponseEntity<JsonNode> create(@AuthenticationPrincipal UUID actor, @RequestHeader("Idempotency-Key") UUID key,
                                           @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "activity", "kind", "authorConfig", "copy", "sourceRevisionId");
        boolean copy = body.has("copy");
        UUID source;
        if (copy) {
            if (!body.path("copy").isBoolean() || !body.path("copy").booleanValue() || body.has("authorConfig")) {
                throw LessonProblem.invalid("copy", "Для копии выберите редакцию без замены её настроек");
            }
            source = uuid(body.get("sourceRevisionId"), "sourceRevisionId");
        } else {
            if (body.has("sourceRevisionId")) {
                throw LessonProblem.invalid("sourceRevisionId", "Для копирования добавьте copy=true");
            }
            source = null;
        }
        String kind = body.has("kind") ? body.path("kind").asText() : source != null && rest.isRestRevision(source) ? "rest" : "quiz";
        if ((!copy && !body.has("kind")) || !java.util.Set.of("quiz", "rest").contains(kind)) {
            throw LessonProblem.invalid("kind", "Выберите quiz или rest");
        }
        var response = commands.once(actor, "activities:" + kind + ":create", key, body, () -> {
            if ("rest".equals(kind)) {
                var saved = copy ? rest.copyDraft(source) : rest.create(body.get("authorConfig"));
                audit.record(actor, copy ? "activity.rest.copy" : "activity.rest.create", saved.id().toString());
                return saved.summary();
            }
            var draft = copy ? quizzes.copyDraft(source) : quizzes.create(body.get("authorConfig"));
            audit.record(actor, copy ? "activity.quiz.copy" : "activity.quiz.create", draft.id().toString());
            return draft.summary();
        });
        return created(response);
    }

    /** Возвращает черновик с закрытым ключом ответов по текущей роли. */
    @GetMapping("/{id}/draft")
    public ResponseEntity<?> draft(@AuthenticationPrincipal UUID actor, @PathVariable UUID id) {
        editor(actor);
        return rest.isRest(id) ? privateView(rest.draft(id)) : privateView(quizzes.getDraft(id));
    }

    /** Показывает черновики уроков, где предстоит явно обновить закреплённую ссылку. */
    @GetMapping("/{id}/usages")
    public ResponseEntity<List<CourseDrafts.ActivityUsage>> usages(@AuthenticationPrincipal UUID actor,
            @PathVariable UUID id, @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "50") int pageSize) {
        editor(actor);
        if (offset < 0 || pageSize < 1 || pageSize > maxPageSize) {
            throw LessonProblem.invalid("pageSize", "Проверьте параметры страницы");
        }
        if (rest.isRest(id)) rest.draft(id); else quizzes.getDraft(id);
        return privateView(drafts.activityUsages(id, offset, pageSize));
    }

    /** Сохраняет только указанную версию черновика. */
    @PutMapping("/{id}/draft")
    public ResponseEntity<?> save(@AuthenticationPrincipal UUID actor, @PathVariable UUID id,
                                                  @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "activity", "expectedVersion", "authorConfig");
        if (rest.isRest(id)) return privateView(rest.update(id, version(body), body.get("authorConfig")));
        return privateView(quizzes.update(id, version(body), body.get("authorConfig")));
    }

    /** Фиксирует прошедшую валидацию редакцию, доступную для размещения. */
    @PostMapping("/{id}/revisions")
    public ResponseEntity<JsonNode> revise(@AuthenticationPrincipal UUID actor, @PathVariable UUID id,
                                          @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "activity", "expectedVersion");
        boolean isRest = rest.isRest(id);
        var response = commands.once(actor, "activities:" + (isRest ? "rest" : "quiz") + ":" + id + ":revise", key, body, () -> {
            if (isRest) {
                var saved = rest.revise(id, version(body));
                audit.record(actor, "activity.rest.revise", saved.id().toString());
                return saved.ref();
            }
            var revision = quizzes.revise(id, version(body));
            audit.record(actor, "activity.quiz.revise", revision.id().toString());
            return revision.ref();
        });
        return created(response);
    }

    private void editor(UUID actor) {
        require(actor == null ? null : users.findById(actor).orElse(null), METHODIST, SUPERADMIN);
    }

    private static long version(JsonNode body) {
        var value = body.path("expectedVersion");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw LessonProblem.invalid("expectedVersion", "Укажите неотрицательную версию черновика");
        }
        return value.longValue();
    }

    private static <T> ResponseEntity<T> privateView(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    private static <T> ResponseEntity<T> created(T value) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(value);
    }
}
