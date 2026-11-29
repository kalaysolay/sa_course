package ru.analystgym.labs;

import static ru.analystgym.content.LessonDocuments.keys;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.LearningFeatures;
import ru.analystgym.identity.repo.UserRepository;
import ru.analystgym.identity.security.Roles;

/** Публичный API REST-сессии проверяет владение и актуальную роль на каждом запросе. */
@RestController
@RequestMapping("/api")
public class RestLabController {
    private final LabCoordinator labs;
    private final RestLabSessions rest;
    private final LearningFeatures features;
    private final CourseCommands commands;
    private final UserRepository users;

    public RestLabController(LabCoordinator labs, RestLabSessions rest, LearningFeatures features,
                             CourseCommands commands, UserRepository users) {
        this.labs = labs;
        this.rest = rest;
        this.features = features;
        this.commands = commands;
        this.users = users;
    }

    /** Создаёт или возвращает закреплённую среду этого пользователя. */
    @PostMapping("/learning/runs/{run}/blocks/{placement}/lab-sessions")
    public ResponseEntity<JsonNode> start(@AuthenticationPrincipal UUID owner, @PathVariable UUID run,
            @PathVariable UUID placement, @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        learner(owner);
        features.requireEnabled();
        keys(body, "labSession");
        return accepted(commands.once(owner, "lab:start:" + run + ":" + placement, key, body,
                () -> rest.start(owner, run, placement)));
    }

    /** Показывает доступные владельцу среды. */
    @GetMapping("/labs/sessions")
    public ResponseEntity<List<LabCoordinator.Session>> active(@AuthenticationPrincipal UUID owner) {
        learner(owner);
        return view(labs.sessions(owner).stream().filter(session -> permitted(owner, session.id())).toList());
    }

    /** Читает состояние сессии без изменения времени жизни. */
    @GetMapping("/labs/sessions/{id}")
    public ResponseEntity<LabCoordinator.Session> session(@AuthenticationPrincipal UUID owner, @PathVariable UUID id) {
        learner(owner);
        access(owner, id);
        return view(labs.get(owner, id));
    }

    /** Выдаёт только учебные ссылки, связанные с текущим поколением. */
    @GetMapping("/labs/sessions/{id}/credentials")
    public ResponseEntity<RestLabSessions.Credentials> credentials(@AuthenticationPrincipal UUID owner, @PathVariable UUID id) {
        learner(owner);
        return view(rest.credentials(owner, id));
    }

    /** Ставит в очередь один ограниченный учебный HTTP-запрос. */
    @PostMapping("/labs/sessions/{id}/operations")
    public ResponseEntity<JsonNode> execute(@AuthenticationPrincipal UUID owner, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        learner(owner);
        features.requireEnabled();
        rest.accessible(owner, id, false);
        keys(body, "operation", "expectedEpoch", "stepId", "command");
        return accepted(commands.once(owner, "lab:execute:" + id, key, body,
                () -> rest.execute(owner, id, epoch(body), body.get("stepId"), body.get("command"))));
    }

    /** Получает результат того же владельца и той же редакции. */
    @GetMapping("/labs/operations/{id}")
    public ResponseEntity<LabCoordinator.Operation> operation(@AuthenticationPrincipal UUID owner, @PathVariable UUID id) {
        learner(owner);
        var result = labs.getOperation(owner, id);
        access(owner, result.sessionId());
        return view(result);
    }

    /** Запрашивает остановку и не выдаёт подтверждение раньше supervisor. */
    @PostMapping("/labs/operations/{id}/cancel")
    public ResponseEntity<LabCoordinator.Operation> cancel(@AuthenticationPrincipal UUID owner, @PathVariable UUID id) {
        learner(owner);
        var operation = labs.getOperation(owner, id);
        access(owner, operation.sessionId());
        return accepted(labs.cancel(owner, id));
    }

    /** Сбрасывает выбранную среду с исходной закреплённой фикстурой. */
    @PostMapping("/labs/sessions/{id}/reset")
    public ResponseEntity<JsonNode> reset(@AuthenticationPrincipal UUID owner, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        learner(owner);
        features.requireEnabled();
        rest.accessible(owner, id, false);
        keys(body, "reset", "expectedEpoch");
        return accepted(commands.once(owner, "lab:reset:" + id, key, body, () -> {
            rest.accessible(owner, id, true);
            return labs.reset(owner, id, epoch(body));
        }));
    }

    /** Позволяет владельцу освободить резерв и после отзыва доступа к уроку. */
    @PostMapping("/labs/sessions/{id}/close")
    public ResponseEntity<JsonNode> close(@AuthenticationPrincipal UUID owner, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        learner(owner);
        var binding = labs.binding(owner, id);
        if ("preview".equals(binding.purpose())) editor(owner);
        keys(body, "close", "expectedEpoch");
        return accepted(commands.once(owner, "lab:close:" + id, key, body, () -> labs.close(owner, id, epoch(body))));
    }

    static long epoch(JsonNode body) {
        var value = body.path("expectedEpoch");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 1) {
            throw LessonProblem.invalid("expectedEpoch", "Укажите текущее поколение среды");
        }
        return value.longValue();
    }

    private void learner(UUID owner) {
        if (owner == null || !users.existsById(owner)) throw LessonProblem.missing();
    }

    private boolean permitted(UUID owner, UUID session) {
        try { access(owner, session); return true; }
        catch (LessonProblem denied) { return false; }
    }

    private void access(UUID owner, UUID id) {
        var binding = labs.binding(owner, id);
        if ("preview".equals(binding.purpose())) editor(owner);
        else rest.accessible(owner, id, false);
    }

    private void editor(UUID owner) {
        var account = users.findById(owner).orElseThrow(LessonProblem::missing);
        if (!List.of(Roles.METHODIST, Roles.SUPERADMIN).contains(account.getRole())) throw LessonProblem.missing();
    }

    private static <T> ResponseEntity<T> view(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(data);
    }

    private static <T> ResponseEntity<T> accepted(T data) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(data);
    }
}
