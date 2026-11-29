package ru.analystgym.labs;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.content.LessonDocuments.string;
import static ru.analystgym.content.LessonDocuments.uuid;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.LearningRuns;
import ru.analystgym.identity.repo.UserRepository;

/** Приём сообщения об ошибке из принадлежащего ученику размещения. */
@RestController
@RequestMapping("/api/learning/runs/{run}/blocks/{placement}/issues")
public class ContentIssueController {
    private final ContentIssues issues;
    private final CourseCommands commands;
    private final LearningRuns runs;
    private final UserRepository users;
    private final int maxMessage;

    /** Подключает проверку владельца, хранилище сообщений и лимит текста. */
    public ContentIssueController(ContentIssues issues, CourseCommands commands, LearningRuns runs, UserRepository users,
                                  @Value("${content.issues.max-message-chars:2000}") int maxMessage) {
        if (maxMessage < 1) throw new IllegalArgumentException("Лимит сообщения должен быть больше нуля");
        this.issues = issues;
        this.commands = commands;
        this.runs = runs;
        this.users = users;
        this.maxMessage = maxMessage;
    }

    /** Принимает только сообщение, необязательную ссылку на проверку и согласие на приложение ответа. */
    @PostMapping
    public ResponseEntity<JsonNode> create(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
                                          @PathVariable UUID placement, @RequestHeader("Idempotency-Key") UUID key,
                                          @RequestBody JsonNode body) {
        if (owner == null || !users.existsById(owner)) throw LessonProblem.missing();
        runs.context(owner, run, placement, false);
        keys(body, "issue", "message", "checkId", "shareSolution");
        var share = body.get("shareSolution");
        if (share != null && !share.isBoolean()) throw LessonProblem.invalid("shareSolution", "Ожидается true или false");
        String message = string(body.get("message"), "message", maxMessage).trim();
        UUID check = body.has("checkId") ? uuid(body.get("checkId"), "checkId") : null;
        var receipt = commands.once(owner, "issue:" + run + ":" + placement, key, body,
                () -> issues.create(owner, run, placement, check, message, share != null && share.booleanValue()));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(receipt);
    }
}
