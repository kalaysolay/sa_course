package ru.analystgym.admin.web;

import static ru.analystgym.content.LessonDocuments.keys;
import static ru.analystgym.identity.security.Roles.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.analystgym.content.LessonDocument;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.RestExercises;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.LearningFeatures;
import ru.analystgym.identity.repo.UserRepository;
import ru.analystgym.labs.LabCoordinator;
import ru.analystgym.labs.LabSettings;

/** Запускает закрытый REST-эталон закреплённого предпросмотра под ролью автора. */
@RestController
@RequestMapping("/api/admin/previews/{preview}/blocks/{placement}/rest-preflight")
public class RestPreviewController {
    private final JdbcClient db;
    private final CourseCommands commands;
    private final LearningFeatures features;
    private final UserRepository users;
    private final RestExercises exercises;
    private final LabCoordinator labs;

    public RestPreviewController(JdbcClient db, CourseCommands commands, LearningFeatures features, UserRepository users,
                                 RestExercises exercises, LabCoordinator labs) {
        this.db = db;
        this.commands = commands;
        this.features = features;
        this.users = users;
        this.exercises = exercises;
        this.labs = labs;
    }

    /** Ставит проверку на отдельную новую среду. Сами команды автору и ученику не выдаются. */
    @PostMapping
    public ResponseEntity<JsonNode> verify(@AuthenticationPrincipal UUID actor, @PathVariable UUID preview,
            @PathVariable UUID placement, @RequestHeader("Idempotency-Key") UUID key, @RequestBody JsonNode body) {
        require(users.findById(actor).orElse(null), METHODIST, SUPERADMIN);
        features.requireEnabled();
        keys(body, "restPreflight");
        var pinned = db.sql("""
                SELECT d.id,d.document::text FROM lesson_author_previews p JOIN lesson_documents d ON d.id=p.document_revision_id
                WHERE p.id=? AND p.owner_id=?
                """).params(preview, actor).query((row, i) -> new Pinned(row.getObject(1, UUID.class),
                        commands.read(row.getString(2), LessonDocument.class))).optional().orElseThrow(LessonProblem::missing);
        var block = pinned.document().blocks().stream()
                .filter(item -> item.id().equals(placement) && item.type().equals("lab.rest"))
                .findFirst().orElseThrow(LessonProblem::missing);
        var result = commands.once(actor, "preview:" + preview + ":rest:" + placement, key, body, () -> {
            var revision = exercises.revision(block.activityRevisionId());
            var payload = exercises.rehearsal(revision);
            var session = labs.start(new LabCoordinator.Context(actor, UUID.randomUUID(), pinned.id(), placement,
                    revision.id(), LabSettings.Kind.REST, "preview"), exercises.provision(revision));
            var operation = labs.restPreflight(actor, session.id(), payload);
            return Map.of("sessionId", session.id(), "operationId", operation.operationId(), "statusUrl", operation.statusUrl());
        });
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(result);
    }

    private record Pinned(UUID id, LessonDocument document) { }
}
