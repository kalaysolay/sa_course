package ru.analystgym.content;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Версии заданий applications@1. Публикация разрешена только после настоящего эталона. */
@Service
public class RestExercises {
    private final JdbcClient db;
    private final ObjectMapper json;
    private final RestDefinition schema;
    private final FixtureCatalog fixtures;
    private final RestFileTransfer files;
    private final int maxGatewayBytes;

    public RestExercises(JdbcClient db, ObjectMapper json, RestDefinition schema, FixtureCatalog fixtures,
                         RestFileTransfer files, @Value("${labs.protection.max-job-payload-bytes:1310720}") int maxGatewayBytes) {
        if (maxGatewayBytes < 1) throw new IllegalArgumentException("Предел закрытых HTTP-команд должен быть положительным");
        this.db = db;
        this.json = json;
        this.schema = schema;
        this.fixtures = fixtures;
        this.files = files;
        this.maxGatewayBytes = maxGatewayBytes;
    }

    /** Закрытый авторский снимок с данными проверки. */
    public record Draft(UUID id, String kind, long version, JsonNode authorConfig) {
        public QuizActivities.Summary summary() {
            return new QuizActivities.Summary(id, kind, version, authorConfig.get("title").asText(), null);
        }
    }

    /** Неизменяемая серверная редакция. */
    public record Revision(UUID id, UUID activityId, long version, JsonNode authorConfig) {
        public QuizActivities.RevisionRef ref() { return new QuizActivities.RevisionRef(id, activityId, version, "rest"); }
    }

    /** Метаданные версионированной библиотеки. */
    public List<QuizActivities.Summary> list(int offset, int size) {
        return db.sql("""
                SELECT a.id,a.draft_version,a.author_config->>'title',
                    (SELECT r.id FROM lesson_activity_revisions r WHERE r.activity_id=a.id
                      ORDER BY r.draft_version DESC LIMIT 1)
                FROM lesson_activities a WHERE a.kind='rest' ORDER BY a.created_at DESC,a.id LIMIT ? OFFSET ?
                """).params(size, offset).query((r, i) -> new QuizActivities.Summary(r.getObject(1, UUID.class),
                        "rest", r.getLong(2), r.getString(3), r.getObject(4, UUID.class))).list();
    }

    /** Создаёт независимое задание после проверки безопасных ссылок. */
    @Transactional
    public Draft create(JsonNode config) {
        var assetIds = validate(config);
        UUID id = UUID.randomUUID();
        db.sql("INSERT INTO lesson_activities(id,kind,author_config) VALUES (?,'rest',CAST(? AS jsonb))")
                .params(id, write(config)).update();
        attachDraftFiles(id, assetIds);
        return new Draft(id, "rest", 0, config);
    }

    /** Копирует закреплённый снимок с новой идентичностью. */
    @Transactional
    public Draft copyDraft(UUID source) {
        return create(revision(source).authorConfig());
    }

    /** Копирует и фиксирует снимок для копии черновика курса. */
    @Transactional
    public Revision copyRevision(UUID source) {
        var draft = copyDraft(source);
        return revise(draft.id(), draft.version());
    }

    /** Узнаёт вид задания для общего редакционного маршрута. */
    public boolean isRest(UUID id) {
        return db.sql("SELECT id FROM lesson_activities WHERE kind='rest' AND id=?")
                .param(id).query(UUID.class).optional().isPresent();
    }

    /** Узнаёт вид точной редакции при копировании урока. */
    public boolean isRestRevision(UUID id) {
        return db.sql("SELECT id FROM lesson_activity_revisions WHERE kind='rest' AND id=?")
                .param(id).query(UUID.class).optional().isPresent();
    }

    /** Возвращает актуальный авторский черновик. */
    public Draft draft(UUID id) { return draft(id, false); }

    /** Сохраняет обновление с оптимистической версией. */
    @Transactional
    public Draft update(UUID id, long expected, JsonNode config) {
        var current = draft(id, true);
        requireVersion(current, expected);
        var assetIds = validate(config);
        db.sql("UPDATE lesson_activities SET author_config=CAST(? AS jsonb),draft_version=draft_version+1 WHERE id=?")
                .params(write(config), id).update();
        db.sql("DELETE FROM lesson_activity_draft_assets WHERE activity_id=?").param(id).update();
        attachDraftFiles(id, assetIds);
        return new Draft(id, "rest", expected + 1, config);
    }

    /** Закрепляет логическую редакцию для размещения и последующего запуска эталона. */
    @Transactional
    public Revision revise(UUID id, long expected) {
        var current = draft(id, true);
        requireVersion(current, expected);
        var existing = db.sql("SELECT id FROM lesson_activity_revisions WHERE activity_id=? AND draft_version=?")
                .params(id, expected).query(UUID.class).optional();
        if (existing.isPresent()) return revision(existing.get());
        var assetIds = validate(current.authorConfig());
        UUID version = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
                VALUES (?,?,'rest',?,CAST(? AS jsonb))
                """).params(version, id, expected, write(current.authorConfig())).update();
        for (UUID assetId : assetIds) {
            db.sql("INSERT INTO lesson_activity_revision_assets(revision_id,asset_id) VALUES (?,?)")
                    .params(version, assetId).update();
        }
        return new Revision(version, id, expected, current.authorConfig());
    }

    /** Возвращает точную редакцию из закреплённой ссылки. */
    public Revision revision(UUID id) {
        return db.sql("""
                SELECT activity_id,draft_version,author_config::text FROM lesson_activity_revisions
                WHERE id=? AND kind='rest'
                """).param(id).query((r, i) -> new Revision(id, r.getObject(1, UUID.class), r.getLong(2), read(r.getString(3))))
                .optional().orElseThrow(LessonProblem::missing);
    }

    /** Определяет наличие подтверждённого прогона именно этой версии. */
    public boolean verified(UUID revision) {
        return db.sql("SELECT operation_id FROM lesson_rest_verifications WHERE activity_revision_id=?")
                .param(revision).query(UUID.class).optional().isPresent();
    }

    /** Формирует закрытое основание создания и сброса рантайма. */
    public JsonNode provision(Revision revision) {
        var config = revision.authorConfig();
        var fixture = fixtures.revision(UUID.fromString(config.get("fixtureRevisionId").asText()));
        if (!fixture.data().path("attachments").isEmpty()) {
            throw LessonProblem.invalid("fixtureRevisionId", "Фикстуры с начальными файлами пока недоступны в локальном рантайме");
        }
        var result = json.createObjectNode().put("trainingAuth", config.get("trainingAuth").asText());
        result.putObject("fixture").set("applications", fixture.data().get("applications"));
        return result;
    }

    /** Готовит ограниченный закрытый эталон с файлами, удерживаемыми точной редакцией. */
    public JsonNode rehearsal(Revision revision) {
        var config = revision.authorConfig();
        var allowed = db.sql("SELECT asset_id FROM lesson_activity_revision_assets WHERE revision_id=?")
                .param(revision.id()).query(UUID.class).set();
        var result = json.createObjectNode();
        var output = result.putArray("actions");
        long bytes = "{\"actions\":[]}".length();
        for (var action : config.path("referenceActions")) {
            var input = action.has("request") ? action.get("request") : config.get("starter");
            var normalized = files.expand(schema.gatewayStarter(input, action.get("authSource").asText()), allowed::contains);
            var entry = json.createObjectNode().put("stepId", action.get("stepId").asText());
            entry.set("request", normalized);
            bytes += write(entry).getBytes(StandardCharsets.UTF_8).length + (output.isEmpty() ? 0 : 1);
            if (bytes > maxGatewayBytes) {
                throw LessonProblem.invalid("referenceActions", "Эталонные запросы с файлами превышают общий предел");
            }
            output.add(entry);
        }
        return result;
    }

    private Draft draft(UUID id, boolean lock) {
        return db.sql("""
                SELECT draft_version,author_config::text FROM lesson_activities WHERE id=? AND kind='rest'
                """ + (lock ? " FOR UPDATE" : "")).param(id)
                .query((r, i) -> new Draft(id, "rest", r.getLong(1), read(r.getString(2))))
                .optional().orElseThrow(LessonProblem::missing);
    }

    private Set<UUID> validate(JsonNode config) {
        UUID id = schema.validate(config);
        var fixture = fixtures.revision(id);
        if (!fixture.kind().equals("rest")) {
            throw LessonProblem.invalid("authorConfig.fixtureRevisionId", "Выберите закреплённую REST-фикстуру");
        }
        if (write(config).length() > 700000) throw LessonProblem.invalid("authorConfig", "Определение упражнения слишком велико");
        var uses = schema.fileUses(config);
        var assetIds = new TreeSet<UUID>();
        for (var use : uses) assetIds.add(use.assetId());
        for (UUID assetId : assetIds) {
            if (db.sql("SELECT id FROM lesson_assets WHERE id=? AND state='ready' FOR KEY SHARE")
                    .param(assetId).query(UUID.class).optional().isEmpty()) {
                var field = uses.stream().filter(use -> use.assetId().equals(assetId)).findFirst().orElseThrow().path();
                throw LessonProblem.invalid(field, "Файл недоступен");
            }
        }
        uses.forEach(files::validate);
        return assetIds;
    }

    private void attachDraftFiles(UUID activityId, Set<UUID> files) {
        for (UUID assetId : files) {
            db.sql("INSERT INTO lesson_activity_draft_assets(activity_id,asset_id) VALUES (?,?)")
                    .params(activityId, assetId).update();
        }
    }

    private static void requireVersion(Draft draft, long expected) {
        if (draft.version() != expected) throw LessonProblem.conflict("version_conflict", "Версия упражнения изменилась");
    }

    private String write(JsonNode value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Не удалось записать упражнение", e); }
    }

    private JsonNode read(String value) {
        try { return json.readTree(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Неверная запись упражнения", e); }
    }
}
