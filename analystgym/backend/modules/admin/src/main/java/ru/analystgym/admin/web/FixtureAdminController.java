package ru.analystgym.admin.web;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.string;
import static ru.analystgym.content.LessonDocuments.uuid;
import static ru.analystgym.identity.security.Roles.METHODIST;
import static ru.analystgym.identity.security.Roles.SUPERADMIN;
import static ru.analystgym.identity.security.Roles.require;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.analystgym.admin.service.AdminAudit;
import ru.analystgym.content.FixtureCatalog;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.identity.repo.UserRepository;

/** Редактор типизированных фикстур REST и SQL. */
@RestController
@RequestMapping("/api/admin/fixtures")
public class FixtureAdminController {
    private final FixtureCatalog fixtures;
    private final CourseCommands commands;
    private final UserRepository users;
    private final AdminAudit audit;
    private final int maxPage;

    public FixtureAdminController(FixtureCatalog fixtures, CourseCommands commands, UserRepository users,
                                  AdminAudit audit, @Value("${content.lessons.max-page-size:100}") int maxPage) {
        this.fixtures = fixtures;
        this.commands = commands;
        this.users = users;
        this.audit = audit;
        this.maxPage = maxPage;
    }

    /** Возвращает страницу доступных автору метаданных. */
    @GetMapping
    public ResponseEntity<List<FixtureCatalog.Summary>> list(@AuthenticationPrincipal UUID actor,
            @RequestParam(required = false) String kind, @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "50") int pageSize) {
        editor(actor);
        if (kind != null) kind(kind);
        if (offset < 0 || pageSize < 1 || pageSize > maxPage) {
            throw LessonProblem.invalid("pageSize", "Проверьте параметры страницы");
        }
        return view(fixtures.list(kind, offset, pageSize));
    }

    /** Создаёт черновик или копию явно выбранной редакции. */
    @PostMapping
    public ResponseEntity<JsonNode> create(@AuthenticationPrincipal UUID actor,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "fixture", "kind", "title", "data", "copy", "sourceRevisionId");
        boolean copy = body.has("copy");
        if (copy && (!body.path("copy").isBoolean() || !body.get("copy").booleanValue()
                || body.has("data") || body.has("title") || body.has("kind"))) {
            throw LessonProblem.invalid("copy", "Укажите copy=true и одну исходную редакцию");
        }
        if (!copy && body.has("sourceRevisionId")) throw LessonProblem.invalid("copy", "Для копии добавьте copy=true");
        var response = commands.once(actor, "fixtures:create", key, body, () -> {
            var saved = copy ? fixtures.copy(uuid(body.get("sourceRevisionId"), "sourceRevisionId"))
                    : fixtures.create(kind(string(body.get("kind"), "kind", 4)), title(body), body.get("data"));
            audit.record(actor, copy ? "fixture.copy" : "fixture.create", saved.id().toString());
            return new FixtureCatalog.Summary(saved.id(), saved.kind(), saved.title(), saved.version(), null);
        });
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(response);
    }

    /** Читает редактируемую структуру и её текущую версию. */
    @GetMapping("/{id}/draft")
    public ResponseEntity<FixtureCatalog.Draft> draft(@AuthenticationPrincipal UUID actor, @PathVariable UUID id) {
        editor(actor);
        return view(fixtures.draft(id));
    }

    /** Применяет сохранение к текущей версии с проверкой всех ссылок. */
    @PutMapping("/{id}/draft")
    public ResponseEntity<FixtureCatalog.Draft> save(@AuthenticationPrincipal UUID actor, @PathVariable UUID id,
            @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "fixture", "expectedVersion", "title", "data");
        return view(fixtures.update(id, version(body), title(body), body.get("data")));
    }

    /** Фиксирует версию, которую позднее можно закрепить за заданием. */
    @PostMapping("/{id}/revisions")
    public ResponseEntity<JsonNode> revise(@AuthenticationPrincipal UUID actor, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "fixture", "expectedVersion");
        var response = commands.once(actor, "fixtures:" + id + ":revise", key, body, () -> {
            var saved = fixtures.revise(id, version(body));
            audit.record(actor, "fixture.revise", saved.id().toString());
            return saved;
        });
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(response);
    }

    /** Читает закреплённую версию для проверки учебных данных. */
    @GetMapping("/revisions/{id}")
    public ResponseEntity<FixtureCatalog.Revision> revision(@AuthenticationPrincipal UUID actor, @PathVariable UUID id) {
        editor(actor);
        return view(fixtures.revision(id));
    }

    private void editor(UUID actor) {
        require(actor == null ? null : users.findById(actor).orElse(null), METHODIST, SUPERADMIN);
    }

    private static String title(JsonNode node) {
        return string(node.get("title"), "title", 240).strip();
    }

    private static String kind(String value) {
        if (!Set.of("rest", "sql").contains(value)) throw LessonProblem.invalid("kind", "Укажите rest или sql");
        return value;
    }

    private static long version(JsonNode body) {
        var value = body.path("expectedVersion");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw LessonProblem.invalid("expectedVersion", "Укажите неотрицательную версию фикстуры");
        }
        return value.longValue();
    }

    private static <T> ResponseEntity<T> view(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
