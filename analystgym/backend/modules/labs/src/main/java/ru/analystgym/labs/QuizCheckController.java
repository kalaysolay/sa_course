package ru.analystgym.labs;

import static ru.analystgym.content.LessonDocuments.keys;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.LearningFeatures;
import ru.analystgym.courses.LearningRuns;
import ru.analystgym.identity.repo.UserRepository;

/** Проверки тестов идут через сервер и привязаны к владельцу прохождения. */
@RestController
@RequestMapping("/api/learning")
public class QuizCheckController {
    private final QuizChecks checks;
    private final CourseCommands commands;
    private final LearningFeatures features;
    private final LearningRuns runs;
    private final RestLabSessions rest;
    private final UserRepository users;
    private final int maxPageSize;

    public QuizCheckController(QuizChecks checks, CourseCommands commands, LearningFeatures features,
                               LearningRuns runs, UserRepository users, RestLabSessions rest,
                               @Value("${content.lessons.max-page-size:100}") int maxPageSize) {
        this.checks = checks;
        this.commands = commands;
        this.features = features;
        this.runs = runs;
        this.rest = rest;
        this.users = users;
        this.maxPageSize = maxPageSize;
    }

    /** Оценивает полный ответ. Повтор того же ключа выдаёт прежнюю проверку. */
    @PostMapping("/runs/{run}/blocks/{placement}/checks")
    public ResponseEntity<?> verify(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
                                          @PathVariable UUID placement, @RequestHeader("Idempotency-Key") UUID key,
                                          @RequestBody JsonNode body) {
        learner(owner);
        features.requireEnabled();
        var pinned = runs.context(owner, run, placement, false);
        if ("lab.rest".equals(pinned.block().type())) {
            keys(body, "check", "sessionId", "expectedEpoch", "throughOperationId");
            var session = ru.analystgym.content.LessonDocuments.uuid(body.get("sessionId"), "sessionId");
            UUID cutoff = body.path("throughOperationId").isNull() ? null
                    : ru.analystgym.content.LessonDocuments.uuid(body.get("throughOperationId"), "throughOperationId");
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(
                    commands.once(owner, "rest:check:" + run + ":" + placement, key, body, () -> {
                        var operation = rest.check(owner, run, placement, session, RestLabController.epoch(body), cutoff);
                        return Map.of("checkId", operation.operationId(), "statusUrl", operation.statusUrl(), "status", operation.status());
                    }));
        }
        keys(body, "check", "answers");
        var receipt = commands.once(owner, "quiz:" + run + ":" + placement, key, body, () ->
                Map.of("id", checks.check(owner, run, placement, body.get("answers"))));
        var id = UUID.fromString(receipt.get("id").textValue());
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(checks.get(owner, id));
    }

    /** Читает результат владельца по ID проверки. */
    @GetMapping("/checks/{check}")
    public ResponseEntity<QuizChecks.Check> check(@AuthenticationPrincipal UUID owner, @PathVariable UUID check) {
        learner(owner);
        var result = checks.get(owner, check);
        if (result.result() == null) {
            throw new LessonProblem(HttpStatus.GONE, "operation_details_expired",
                    "Срок хранения подробностей проверки истёк", List.of());
        }
        return privateView(result);
    }

    /** Читает страницу истории блока. */
    @GetMapping("/runs/{run}/blocks/{placement}/checks")
    public ResponseEntity<List<QuizChecks.Check>> history(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
                                                         @PathVariable UUID placement,
                                                         @RequestParam(defaultValue = "0") int offset,
                                                         @RequestParam(defaultValue = "50") int pageSize) {
        learner(owner);
        if (offset < 0 || pageSize < 1 || pageSize > maxPageSize) throw LessonProblem.invalid("pageSize", "Проверьте параметры страницы");
        return privateView(checks.history(owner, run, placement, offset, pageSize));
    }

    private void learner(UUID owner) {
        if (owner == null || !users.existsById(owner)) throw LessonProblem.missing();
    }

    private static <T> ResponseEntity<T> privateView(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
