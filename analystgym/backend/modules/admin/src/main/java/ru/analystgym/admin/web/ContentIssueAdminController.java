package ru.analystgym.admin.web;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.string;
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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.analystgym.admin.service.AdminAudit;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.identity.repo.UserRepository;
import ru.analystgym.labs.ContentIssues;

/** Очередь ошибок учебного содержания для методистов и суперадминистраторов. */
@RestController
@RequestMapping("/api/admin/content-issues")
public class ContentIssueAdminController {
    private final ContentIssues issues;
    private final UserRepository users;
    private final AdminAudit audit;
    private final int maxPage;
    private final int maxResolution;

    /** Подключает актуальную проверку роли и аудит закрытия обращения. */
    public ContentIssueAdminController(ContentIssues issues, UserRepository users, AdminAudit audit,
                                       @Value("${content.lessons.max-page-size:100}") int maxPage,
                                       @Value("${content.issues.max-resolution-chars:2000}") int maxResolution) {
        if (maxResolution < 1) throw new IllegalArgumentException("Лимит решения должен быть больше нуля");
        this.issues = issues;
        this.users = users;
        this.audit = audit;
        this.maxPage = maxPage;
        this.maxResolution = maxResolution;
    }

    /** Страница новых или закрытых обращений без имеющихся у ученика приватных проверок. */
    @GetMapping
    public ResponseEntity<List<ContentIssues.Issue>> list(@AuthenticationPrincipal UUID actor,
            @RequestParam(defaultValue = "new") String status, @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "25") int pageSize) {
        editor(actor);
        if (!Set.of("new", "resolved").contains(status)) throw LessonProblem.invalid("status", "Укажите статус new или resolved");
        if (offset < 0 || pageSize < 1 || pageSize > maxPage) throw LessonProblem.invalid("pageSize", "Проверьте параметры страницы");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(issues.list(status, offset, pageSize));
    }

    /** Фиксирует закрытие и действие редактора в одной транзакции. */
    @PutMapping("/{id}")
    @Transactional
    public ResponseEntity<ContentIssues.Issue> resolve(@AuthenticationPrincipal UUID actor, @PathVariable UUID id,
                                                        @RequestBody JsonNode body) {
        editor(actor);
        keys(body, "issue", "expectedVersion", "status", "resolution");
        if (!"resolved".equals(body.path("status").asText())) throw LessonProblem.invalid("status", "Изменение допускает только статус resolved");
        var version = body.path("expectedVersion");
        if (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0) {
            throw LessonProblem.invalid("expectedVersion", "Укажите версию обращения");
        }
        var resolved = issues.resolve(actor, id, version.longValue(), string(body.get("resolution"), "resolution", maxResolution).trim());
        audit.record(actor, "lesson.issue.resolve", id.toString());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(resolved);
    }

    private void editor(UUID actor) {
        require(actor == null ? null : users.findById(actor).orElse(null), METHODIST, SUPERADMIN);
    }
}
