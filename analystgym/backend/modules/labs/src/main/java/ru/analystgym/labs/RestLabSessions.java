package ru.analystgym.labs;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.analystgym.content.LessonDocuments;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.RestDefinition;
import ru.analystgym.content.RestExercises;
import ru.analystgym.content.RestFileTransfer;
import ru.analystgym.courses.LearningRuns;

/** Привязывает REST-команды к владельцу, версии задания и текущему поколению среды. */
@Service
public class RestLabSessions {
    private final LabCoordinator labs;
    private final LearningRuns runs;
    private final RestExercises exercises;
    private final RestDefinition schema;
    private final LessonDocuments documents;
    private final RestFileTransfer files;
    private final String secret;

    public RestLabSessions(LabCoordinator labs, LearningRuns runs, RestExercises exercises, RestDefinition schema,
                           LessonDocuments documents, RestFileTransfer files,
                           @Value("${labs.control.secret:}") String secret) {
        this.labs = labs;
        this.runs = runs;
        this.exercises = exercises;
        this.schema = schema;
        this.documents = documents;
        this.files = files;
        this.secret = secret;
    }

    /** Ссылки на учебные полномочия. Служебный секрет и значения заголовков остаются в рантайме. */
    public record Credentials(String mode, String readRef, String writeRef) { }

    /** Начинает среду, опираясь на закреплённую в прохождении редакцию. */
    public LabCoordinator.Session start(UUID owner, UUID run, UUID placement) {
        var context = runs.context(owner, run, placement, true);
        if (!"lab.rest".equals(context.block().type())) throw LessonProblem.missing();
        var revision = exercises.revision(context.block().activityRevisionId());
        return labs.start(new LabCoordinator.Context(owner, run, context.lesson().revisionId(), placement,
                revision.id(), LabSettings.Kind.REST, "learner"), exercises.provision(revision));
    }

    /** Перепроверяет закреплённую версию, включая исключение упражнения автором. */
    public LabCoordinator.Binding accessible(UUID owner, UUID id, boolean execution) {
        return access(owner, id, execution).binding();
    }

    private record Access(LabCoordinator.Binding binding, LearningRuns.Context course) { }

    private Access access(UUID owner, UUID id, boolean execution) {
        var binding = labs.binding(owner, id);
        if (!"learner".equals(binding.purpose()) || !"rest".equals(binding.session().kind())) throw LessonProblem.missing();
        var current = runs.context(owner, binding.contextId(), binding.placementId(), execution);
        if (!binding.revisionId().equals(current.block().activityRevisionId())) throw LessonProblem.missing();
        return new Access(binding, current);
    }

    /** Возвращает учебные ссылки, непереносимые в другой session или epoch. */
    public Credentials credentials(UUID owner, UUID session) {
        var binding = accessible(owner, session, false);
        var mode = exercises.revision(binding.revisionId()).authorConfig().get("trainingAuth").asText();
        return "none".equals(mode) ? new Credentials(mode, null, null) : new Credentials(mode,
                reference(owner, binding.session(), "session.read"), reference(owner, binding.session(), "session.write"));
    }

    /** Выполняет ранее провалидированную учебную команду через отдельный рантайм. */
    public LabCoordinator.Operation execute(UUID owner, UUID session, long epoch, JsonNode step, JsonNode input) {
        var access = access(owner, session, true);
        var binding = access.binding();
        var config = exercises.revision(binding.revisionId()).authorConfig();
        schema.requireStep(step, config);
        String source = auth(owner, binding, config.path("trainingAuth").asText(), input == null ? null : input.get("auth"));
        var request = schema.learnerRequest(input, schema.forStep(config, step), source).put("stepId", step.asText());
        if (RestDefinition.fileUse(request.path("body"), "command.body").isPresent()) {
            var workspace = binding.session();
            if (workspace.epoch() != epoch) throw LessonProblem.conflict("epoch_conflict", "Поколение среды изменилось");
            if (!"ready".equals(workspace.status())) throw LessonProblem.conflict("session_not_ready", "Среда пока недоступна");
            var pinnedStarter = RestDefinition.fileUse(schema.forStep(config, step).path("starter").path("body"), "authorConfig.starter.body");
            files.expand(request, asset -> pinnedStarter.filter(file -> file.assetId().equals(asset)).isPresent()
                    || documents.assets(access.course().lesson().document()).stream().anyMatch(file -> file.id().equals(asset)));
        }
        return labs.execute(owner, session, epoch, request, !"GET".equals(request.get("method").asText()));
    }

    /** Проверка читает состояние после выбранной команды и сохраняет оценку отдельно. */
    public LabCoordinator.Operation check(UUID owner, UUID run, UUID placement, UUID session, long epoch, UUID cutoff) {
        var binding = accessible(owner, session, true);
        if (!run.equals(binding.contextId()) || !placement.equals(binding.placementId())) throw LessonProblem.missing();
        return labs.check(owner, session, epoch, cutoff, null);
    }

    private String auth(UUID owner, LabCoordinator.Binding binding, String mode, JsonNode value) {
        LessonDocuments.keys(value, "command.auth", "mode", "credentialRef");
        String selected = LessonDocuments.string(value.get("mode"), "command.auth.mode", 20);
        if ("none".equals(selected) && !value.has("credentialRef")) return "none";
        if (!mode.equals(selected) || "none".equals(selected)) {
            throw LessonProblem.invalid("command.auth.mode", "Выберите учебную схему этой сессии");
        }
        var ref = LessonDocuments.string(value.get("credentialRef"), "command.auth.credentialRef", 64);
        for (String source : java.util.List.of("session.read", "session.write")) {
            if (java.security.MessageDigest.isEqual(ref.getBytes(StandardCharsets.UTF_8),
                    reference(owner, binding.session(), source).getBytes(StandardCharsets.UTF_8))) return source;
        }
        throw LessonProblem.invalid("command.auth.credentialRef", "Ссылка не принадлежит текущей учебной среде");
    }

    private String reference(UUID owner, LabCoordinator.Session session, String source) {
        if (secret.length() < 32) throw new IllegalStateException("Локальный учебный рантайм не настроен");
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String scope = String.join(":", "rest-credential", owner.toString(), session.id().toString(),
                    Long.toString(session.epoch()), Long.toString(session.resourceEpoch()), source);
            return HexFormat.of().formatHex(mac.doFinal(scope.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("Невозможно подготовить учебную ссылку", e);
        }
    }
}
