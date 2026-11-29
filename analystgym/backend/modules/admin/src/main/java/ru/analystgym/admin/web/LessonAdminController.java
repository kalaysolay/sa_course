package ru.analystgym.admin.web;

import static ru.analystgym.content.LessonDocuments.*;
import static ru.analystgym.identity.security.Roles.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.analystgym.admin.service.AdminAudit;
import ru.analystgym.content.LessonDocuments;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.CourseDrafts;
import ru.analystgym.courses.CourseDto;
import ru.analystgym.courses.CourseReleases;
import ru.analystgym.courses.LearningRuns;
import ru.analystgym.identity.repo.UserRepository;

/** Серверная редакторская программы, документов и публикаций. */
@RestController
@RequestMapping("/api/admin")
public class LessonAdminController {
    private final UserRepository users;
    private final CourseDrafts drafts;
    private final CourseReleases releases;
    private final LessonDocuments documents;
    private final LessonPreviews previews;
    private final CourseCommands commands;
    private final AdminAudit audit;
    private final int maxPageSize;
    private final LearningRuns learning;

    public LessonAdminController(UserRepository users, CourseDrafts drafts, CourseReleases releases,
                                 LessonDocuments documents, LessonPreviews previews, CourseCommands commands,
                                 AdminAudit audit, LearningRuns learning,
                                 @Value("${content.lessons.max-page-size:100}") int maxPageSize) {
        this.users = users;
        this.drafts = drafts;
        this.releases = releases;
        this.documents = documents;
        this.previews = previews;
        this.commands = commands;
        this.audit = audit;
        this.maxPageSize = maxPageSize;
        this.learning = learning;
    }

    /** Список курсов и их текущих черновиков. */
    @GetMapping("/courses")
    public ResponseEntity<List<CourseDto.Draft>> list(@AuthenticationPrincipal UUID actor,
                                                      @RequestParam(defaultValue = "0") int offset,
                                                      @RequestParam(defaultValue = "50") int pageSize) {
        editor(actor);
        if (offset < 0 || pageSize < 1 || pageSize > maxPageSize) {
            throw LessonProblem.invalid("pageSize", "Проверьте параметры страницы");
        }
        return privateView(drafts.list(offset, pageSize));
    }

    /** Создаёт курс или возвращает сохранённый результат повторной команды. */
    @PostMapping("/courses")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode create(@AuthenticationPrincipal UUID actor, @RequestHeader("Idempotency-Key") UUID key,
                           @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "course", "slug", "title", "description", "audience", "outcomes");
        var metadata = metadata(body);
        return commands.once(actor, "course:create", key, body, () -> {
            var created = drafts.create(metadata);
            audit.record(actor, "course.create", created.id().toString());
            return created;
        });
    }

    /** Возвращает черновик и его версию. */
    @GetMapping("/courses/{course}/draft")
    public ResponseEntity<CourseDto.Draft> draft(@AuthenticationPrincipal UUID actor, @PathVariable UUID course) {
        editor(actor);
        return privateView(drafts.get(course));
    }

    /** Меняет метаданные без затрагивания опубликованной редакции. */
    @PutMapping("/courses/{course}/draft")
    public CourseDto.Draft metadata(@AuthenticationPrincipal UUID actor, @PathVariable UUID course, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "course", "expectedVersion", "slug", "title", "description", "audience", "outcomes");
        return drafts.update(course, version(body), metadata(body));
    }

    /** Копирует программу и её блоки под новым адресом. */
    @PostMapping("/courses/{course}/clone")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode cloneCourse(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                               @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "clone", "expectedVersion", "slug", "title", "activityMode");
        var mode = activityMode(body);
        return commands.once(actor, "course:" + course + ":clone", key, body, () ->
                drafts.cloneCourse(course, version(body), slug(body), body.has("title") ? title(body) : null, mode));
    }

    /** Добавляет модуль. */
    @PostMapping("/courses/{course}/modules")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode addModule(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                              @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "module", "expectedVersion", "title", "position");
        return commands.once(actor, "course:" + course + ":module", key, body, () ->
                drafts.addModule(course, version(body), title(body), position(body)));
    }

    /** Меняет название модуля. */
    @PutMapping("/courses/{course}/modules/{module}")
    public CourseDto.Draft renameModule(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                                       @PathVariable UUID module, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "module", "expectedVersion", "title");
        return drafts.renameModule(course, version(body), module, title(body));
    }

    /** Убирает модуль и подтверждённые уроки из черновой программы. */
    @DeleteMapping("/courses/{course}/modules/{module}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeModule(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                             @PathVariable UUID module, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "module", "expectedVersion", "lessonIds");
        drafts.removeModule(course, version(body), module, ids(body.get("lessonIds"), "lessonIds"));
    }

    /** Добавляет урок и пустой документ. */
    @PostMapping("/courses/{course}/lessons")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode addLesson(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                              @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "lesson", "expectedVersion", "moduleId", "position", "title", "objective", "durationMinutes", "preview");
        return commands.once(actor, "course:" + course + ":lesson", key, body, () ->
                drafts.addLesson(course, version(body), id(body, "moduleId"), position(body), settings(body)));
    }

    /** Обновляет настройки урока. */
    @PutMapping("/courses/{course}/lessons/{lesson}")
    public CourseDto.Draft updateLesson(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                                       @PathVariable UUID lesson, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "lesson", "expectedVersion", "title", "objective", "durationMinutes", "preview");
        return drafts.updateLesson(course, version(body), lesson, settings(body));
    }

    /** Убирает урок из черновой программы. */
    @DeleteMapping("/courses/{course}/lessons/{lesson}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeLesson(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                             @PathVariable UUID lesson, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "lesson", "expectedVersion");
        drafts.removeLesson(course, version(body), lesson);
    }

    /** Копирует урок и создаёт независимые идентификаторы блоков. */
    @PostMapping("/courses/{course}/lessons/{lesson}/clone")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode cloneLesson(@AuthenticationPrincipal UUID actor, @PathVariable UUID course, @PathVariable UUID lesson,
                               @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "clone", "expectedVersion", "moduleId", "position", "activityMode");
        var mode = activityMode(body);
        return commands.once(actor, "course:" + course + ":lesson:" + lesson + ":clone", key, body, () ->
                drafts.cloneLesson(course, version(body), lesson, id(body, "moduleId"), position(body), mode));
    }

    /** Атомарно заменяет порядок модулей и уроков. */
    @PutMapping("/courses/{course}/order")
    public CourseDto.Draft order(@AuthenticationPrincipal UUID actor, @PathVariable UUID course, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "order", "expectedVersion", "modules");
        var order = new ArrayList<CourseDto.ModuleOrder>();
        for (var module : array(body.get("modules"), "modules", 500)) {
            keys(module, "modules", "id", "lessonIds");
            order.add(new CourseDto.ModuleOrder(id(module, "id"), ids(module.get("lessonIds"), "lessonIds")));
        }
        return drafts.order(course, version(body), order);
    }

    /** Читает редактируемый документ урока. */
    @GetMapping("/courses/{course}/lessons/{lesson}/document")
    public ResponseEntity<CourseDrafts.DocumentResult> document(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                                                              @PathVariable UUID lesson) {
        editor(actor);
        return privateView(drafts.document(course, lesson));
    }

    /** Сохраняет новый документ при совпадении версии программы. */
    @PutMapping("/courses/{course}/lessons/{lesson}/document")
    public CourseDrafts.DocumentResult saveDocument(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                                                    @PathVariable UUID lesson, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "save", "expectedVersion", "document");
        return drafts.saveDocument(course, version(body), documents.parse(lesson, body.get("document")));
    }

    /** Валидация снимка перед отдельной командой публикации. */
    @PostMapping("/courses/{course}/preflights")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public JsonNode preflight(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                             @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "preflight", "expectedVersion");
        return commands.once(actor, "course:" + course + ":preflight", key, body, () -> releases.preflight(course, version(body)));
    }

    /** Результат проверки с адресуемыми ошибками. */
    @GetMapping("/courses/{course}/preflights/{preflight}")
    public ResponseEntity<CourseDto.Preflight> preflight(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                                                         @PathVariable UUID preflight) {
        editor(actor);
        return privateView(releases.preflightResult(course, preflight));
    }

    /** Фиксирует проверенный снимок как новую опубликованную редакцию. */
    @PostMapping("/courses/{course}/releases")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode publish(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                           @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "publish", "expectedDraftVersion", "preflightId");
        return audited(actor, "course.publish", course, key, body, () ->
                releases.publish(actor, course, number(body, "expectedDraftVersion", Long.MAX_VALUE), id(body, "preflightId")));
    }

    /** История неизменяемых релизов курса. */
    @GetMapping("/courses/{course}/releases")
    public ResponseEntity<List<CourseDto.Release>> releases(@AuthenticationPrincipal UUID actor, @PathVariable UUID course) {
        editor(actor);
        return privateView(releases.history(course));
    }

    /** Снимает курс с витрины. */
    @PostMapping("/courses/{course}/archive")
    public JsonNode archive(@AuthenticationPrincipal UUID actor, @PathVariable UUID course,
                           @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "archive", "expectedVersion");
        return audited(actor, "course.archive", course, key, body, () -> releases.archive(course, version(body)));
    }

    /** Прекращает выдачу отозванного релиза. */
    @PostMapping("/releases/{release}/withdraw")
    public JsonNode withdraw(@AuthenticationPrincipal UUID actor, @PathVariable UUID release,
                            @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "withdraw", "reason");
        String reason = string(body.get("reason"), "reason", 2000);
        return audited(actor, "course.withdraw", release, key, body, () -> releases.withdraw(release, reason));
    }

    /** Исключает обязательный блок с записью причины в аудит. */
    @PostMapping("/releases/{release}/waivers")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode waive(@AuthenticationPrincipal UUID actor, @PathVariable UUID release,
                         @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "waiver", "placementId", "reason");
        return audited(actor, "course.waiver", release, key, body, () ->
                learning.waive(actor, release, id(body, "placementId"), string(body.get("reason"), "reason", 2000)));
    }

    /** Создаёт независимый снимок урока для редакционного просмотра. */
    @PostMapping("/previews")
    @ResponseStatus(HttpStatus.CREATED)
    public JsonNode createPreview(@AuthenticationPrincipal UUID actor, @RequestHeader("Idempotency-Key") UUID key,
                                 @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "preview", "courseId", "lessonId", "expectedVersion");
        return commands.once(actor, "course:" + id(body, "courseId") + ":preview", key, body, () ->
                previews.create(actor, id(body, "courseId"), id(body, "lessonId"), version(body)));
    }

    /** Снимок доступен редакторам и рецензентам для чтения. */
    @GetMapping("/previews/{preview}")
    public ResponseEntity<CourseDto.LessonView> preview(@AuthenticationPrincipal UUID actor, @PathVariable UUID preview) {
        require(users.findById(actor).orElse(null), METHODIST, REVIEWER, SUPERADMIN);
        return privateView(previews.get(preview));
    }

    private void editor(UUID actor) {
        require(users.findById(actor).orElse(null), METHODIST, SUPERADMIN);
    }

    private JsonNode audited(UUID actor, String action, UUID target, UUID key, JsonNode body, Supplier<?> write) {
        return commands.once(actor, action + ":" + target, key, body, () -> {
            Object result = write.get();
            audit.record(actor, action, target.toString());
            return result;
        });
    }

    private static CourseDrafts.Metadata metadata(JsonNode body) {
        var outcomes = new ArrayList<String>();
        if (body.has("outcomes")) {
            for (var item : array(body.get("outcomes"), "outcomes", 50)) outcomes.add(string(item, "outcomes", 1000));
        }
        return new CourseDrafts.Metadata(slug(body), title(body), optional(body, "description", 12000),
                optional(body, "audience", 2000), outcomes);
    }

    private static CourseDrafts.LessonSettings settings(JsonNode body) {
        long duration = number(body, "durationMinutes", 1440);
        if (duration < 1) throw LessonProblem.invalid("durationMinutes", "Укажите длительность в минутах");
        var preview = body.path("preview");
        if (!preview.isBoolean()) throw LessonProblem.invalid("preview", "Ожидается логическое значение");
        return new CourseDrafts.LessonSettings(title(body), optional(body, "objective", 2000), (int) duration, preview.booleanValue());
    }

    private static String activityMode(JsonNode body) {
        if (!body.has("activityMode")) return null;
        var mode = string(body.get("activityMode"), "activityMode", 20);
        if (!List.of("reuse", "copy").contains(mode)) {
            throw LessonProblem.invalid("activityMode", "Выберите поддерживаемый режим копирования");
        }
        return mode;
    }

    private static String slug(JsonNode body) {
        var slug = string(body.get("slug"), "slug", 120);
        if (!slug.matches("[a-z0-9]+(?:-[a-z0-9]+)*") || slug.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")) {
            throw LessonProblem.invalid("slug", "Используйте строчные латинские буквы, цифры и дефис");
        }
        return slug;
    }

    private static String title(JsonNode body) { return string(body.get("title"), "title", 240).strip(); }
    private static UUID id(JsonNode body, String field) { return uuid(body.get(field), field); }
    private static long version(JsonNode body) { return number(body, "expectedVersion", Long.MAX_VALUE); }
    private static int position(JsonNode body) { return (int) number(body, "position", 5000); }

    private static String optional(JsonNode body, String field, int max) {
        var value = body.get(field);
        if (value == null) return "";
        if (!value.isTextual() || value.textValue().length() > max) {
            throw LessonProblem.invalid(field, "Ожидается строка до " + max + " символов");
        }
        return value.textValue().strip();
    }

    private static long number(JsonNode body, String field, long max) {
        var value = body.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0 || value.longValue() > max) {
            throw LessonProblem.invalid(field, "Ожидается целое число в допустимых пределах");
        }
        return value.longValue();
    }

    private static JsonNode array(JsonNode node, String path, int max) {
        if (node == null || !node.isArray() || node.size() > max) {
            throw LessonProblem.invalid(path, "Ожидается массив до " + max + " элементов");
        }
        return node;
    }

    private static List<UUID> ids(JsonNode node, String path) {
        var ids = new ArrayList<UUID>();
        for (var value : array(node, path, 5000)) ids.add(uuid(value, path));
        return ids;
    }

    private static <T> ResponseEntity<T> privateView(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
