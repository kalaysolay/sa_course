package ru.analystgym.practice.web;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import ru.analystgym.practice.domain.Draft;
import ru.analystgym.practice.service.PracticeService;
import ru.analystgym.practice.web.PracticeDto.AttemptSummary;
import ru.analystgym.practice.web.PracticeDto.AttemptView;
import ru.analystgym.practice.web.PracticeDto.DraftRequest;
import ru.analystgym.practice.web.PracticeDto.DraftResponse;
import ru.analystgym.practice.web.PracticeDto.MyAttempt;
import ru.analystgym.practice.web.PracticeDto.SubmitRequest;
import ru.analystgym.practice.web.PracticeDto.SubmitResponse;
import ru.analystgym.practice.web.PracticeDto.TaskDetail;

/**
 * Контур практики (Фаза 2). Черновики/попытки/эталон — только своим,
 * полное тело задачи (без эталона) — публично, как условие в task.js.
 * Submit всегда отвечает 202: ревью считается асинхронно воркером,
 * фронт опрашивает GET /api/attempts/{id}.
 */
@RestController
@RequestMapping("/api")
public class PracticeController {

    private final PracticeService practice;
    private final ru.analystgym.review.ReviewPipeline pipeline;
    private final ru.analystgym.practice.service.ReviewRevisions revisions;
    @org.springframework.beans.factory.annotation.Value("${review.engine:mock}") private String engine;

    public PracticeController(PracticeService practice, ru.analystgym.review.ReviewPipeline pipeline,ru.analystgym.practice.service.ReviewRevisions revisions) {
        this.practice = practice;
        this.pipeline = pipeline;
        this.revisions=revisions;
    }

    @PutMapping("/tasks/{id}/draft")
    public DraftResponse saveDraft(
            @PathVariable String id,
            @RequestBody DraftRequest body,
            Authentication authentication) {
        UUID userId = currentUser(authentication);
        Draft draft;
        try {
            draft = practice.saveDraft(userId, id, body == null ? null : body.tabs(),
                    body == null ? null : body.version());
        } catch (org.springframework.dao.OptimisticLockingFailureException
                | org.springframework.dao.DataIntegrityViolationException conflict) {
            // Обрабатываем гонку только черновиков: другие ошибки API не маскируем этим кодом.
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT, "draft_conflict");
        }
        return new DraftResponse(id, draft == null ? emptyTabs() : draft.getTabs(),
                draft.getUpdatedAt() == null ? null : draft.getUpdatedAt().toString(), draft.getVersion());
    }

    @GetMapping("/tasks/{id}/draft")
    public DraftResponse getDraft(@PathVariable String id, Authentication authentication) {
        UUID userId = currentUser(authentication);
        Draft draft = practice.draftOf(userId, id);
        if (draft == null) {
            return new DraftResponse(id, emptyTabs(), null, null);
        }
        return new DraftResponse(id, draft.getTabs(),
                draft.getUpdatedAt() == null ? null : draft.getUpdatedAt().toString(), draft.getVersion());
    }

    @PostMapping("/attempts")
    public ResponseEntity<SubmitResponse> submit(
            @RequestBody SubmitRequest body,
            @RequestHeader(value = "Idempotency-Key") String idempotencyKey,
            Authentication authentication) {
        UUID userId = currentUser(authentication);
        if (body == null || body.taskId() == null || body.taskId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskId required");
        }
        practice.submit(userId, body.taskId(), body.tabs(), idempotencyKey, body.taskVersion());
        // 202 и для новой, и для повторной (идемпотентной) отправки:
        // работа уже принята, результат — polling.
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(practice.submission(userId, idempotencyKey.trim()));
    }

    @GetMapping("/attempts/submissions/{key}")
    public SubmitResponse submission(@PathVariable String key, Authentication authentication) {
        return practice.submission(currentUser(authentication), key);
    }

    @GetMapping("/attempts/{id}/context")
    public JsonNode context(@PathVariable UUID id, Authentication authentication) {
        return practice.taskContext(currentUser(authentication), id);
    }

    @GetMapping("/attempts/{id}/revisions")
    public List<Map<String,Object>> revisions(@PathVariable UUID id,Authentication auth) {
        practice.attemptView(currentUser(auth),id);
        return revisions.history(id);
    }

    /** Лимиты ревью публичны; freeQuota есть только у вошедшего без пакета, чтобы показать остаток до отправки. */
    @GetMapping("/review/limits")
    public Map<String,Object> limits(Authentication authentication) {
        var l=pipeline.limits();
        Map<String,Object> result = new java.util.HashMap<>(Map.of("maxSolutionChars",l.maxSolutionChars(),"maxInputBytes",l.maxInputBytes(),"maxOutputTokens",l.maxOutputTokens(),
                "tokenBudget",l.tokenBudget(),"maxCalls",l.maxCalls(),"engine",engine,"qualityStatus","uncalibrated"));
        if (authentication != null && authentication.getPrincipal() instanceof UUID userId) {
            practice.freeQuota(userId).ifPresent(quota -> result.put("freeQuota", quota));
        }
        return result;
    }

    /** Коды нужны фронту, чтобы отличить конфликт версии от повторного использования ключа. */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> rejected(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("error", error.getReason() == null ? "request_rejected" : error.getReason()));
    }

    @GetMapping("/attempts/{attemptId}")
    public AttemptView attempt(@PathVariable UUID attemptId, Authentication authentication) {
        return practice.attemptView(currentUser(authentication), attemptId);
    }

    /** Лента попыток для кабинета: свои, свежие первые, с названием задачи и баллом. */
    @GetMapping("/attempts/mine")
    public List<MyAttempt> mine(
            @RequestParam(required = false, defaultValue = "20") int limit,
            Authentication authentication) {
        return practice.myAttempts(currentUser(authentication), limit);
    }

    @GetMapping("/tasks/{id}/attempts")
    public List<AttemptSummary> history(@PathVariable String id, Authentication authentication) {
        return practice.history(currentUser(authentication), id);
    }

    @GetMapping("/tasks/{id}/detail")
    public TaskDetail detail(@PathVariable String id) {
        return practice.taskDetail(id);
    }

    @GetMapping("/tasks/{id}/reference")
    public JsonNode reference(@PathVariable String id, Authentication authentication) {
        return practice.reference(currentUser(authentication), id);
    }

    /** Эталон закрыт — 403 с кодом, а не 404: задача существует, прав нет. */
    @ExceptionHandler(ReferenceLockedException.class)
    public ResponseEntity<Map<String, String>> referenceLocked(ReferenceLockedException error) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "reference_locked"));
    }

    /** Квота Free исчерпана — 402: это предложение оформить Pro, а не запрет. */
    @ExceptionHandler(QuotaExceededException.class)
    public ResponseEntity<Map<String, String>> quotaExceeded(QuotaExceededException error) {
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
                .body(Map.of("error", "quota_exhausted"));
    }

    private static UUID currentUser(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID userId)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return userId;
    }

    private static JsonNode emptyTabs() {
        return JsonNodeFactory.instance.arrayNode();
    }
}
