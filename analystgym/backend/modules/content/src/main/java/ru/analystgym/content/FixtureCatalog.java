package ru.analystgym.content;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Хранит редакционные фикстуры и точные неизменяемые редакции. */
@Service
public class FixtureCatalog {
    private static final String DRAFT_FIELDS = "id,kind,title,draft_version,data::text";
    private static final String REVISION_FIELDS = "id,fixture_id,kind,title,draft_version,data::text";
    private final JdbcClient db;
    private final ObjectMapper json;
    private final FixtureSchema schema;
    private final AssetService assets;
    private final int maxBytes;

    public FixtureCatalog(JdbcClient db, ObjectMapper json, FixtureSchema schema, AssetService assets,
                          @Value("${content.fixtures.max-bytes:1048576}") int maxBytes) {
        if (maxBytes < 1) throw new IllegalArgumentException("Предел размера фикстуры должен быть положительным");
        this.db = db;
        this.json = json;
        this.schema = schema;
        this.assets = assets;
        this.maxBytes = maxBytes;
    }

    /** Метаданные для списка выбора. */
    public record Summary(UUID id, String kind, String title, long version, UUID latestRevisionId) { }
    /** Черновик с версией для оптимистического сохранения. */
    public record Draft(UUID id, String kind, String title, long version, JsonNode data) { }
    /** Данные, которые фиксирует ссылка на конкретную редакцию. */
    public record Revision(UUID id, UUID fixtureId, String kind, String title, long version, JsonNode data) { }
    /** Лёгкая ссылка на редакцию, пригодная для квитанции создания. */
    public record RevisionRef(UUID id, UUID fixtureId, String kind, String title, long version) { }

    /** Читает страницу библиотеки без полных строк фикстур. */
    public List<Summary> list(String kind, int offset, int size) {
        return db.sql("""
                SELECT f.id,f.kind,f.title,f.draft_version,
                   (SELECT r.id FROM lesson_fixture_revisions r WHERE r.fixture_id=f.id
                    ORDER BY draft_version DESC LIMIT 1)
                FROM lesson_fixtures f WHERE CAST(? AS text) IS NULL OR f.kind=?
                ORDER BY f.created_at DESC,f.id LIMIT ? OFFSET ?
                """).params(kind, kind, size, offset).query((row, index) -> new Summary(row.getObject(1, UUID.class),
                        row.getString(2), row.getString(3), row.getLong(4), row.getObject(5, UUID.class))).list();
    }

    /** Создаёт самостоятельный черновик. */
    @Transactional
    public Draft create(String kind, String title, JsonNode data) {
        var encoded = encode(data);
        var fileIds = validate(kind, data);
        UUID id = UUID.randomUUID();
        db.sql("INSERT INTO lesson_fixtures(id,kind,title,data) VALUES (?,?,?,CAST(? AS jsonb))")
                .params(id, kind, title, encoded).update();
        attachDraftFiles(id, fileIds);
        return new Draft(id, kind, title, 0, data);
    }

    /** Копирует зафиксированную версию вместо изменяемой записи библиотеки. */
    @Transactional
    public Draft copy(UUID source) {
        var revision = revision(source);
        return create(revision.kind(), revision.title(), revision.data());
    }

    /** Читает актуальную версию авторского черновика. */
    public Draft draft(UUID id) {
        return draft(id, false);
    }

    /** Сохраняет данные и их ссылки в одной транзакции. */
    @Transactional
    public Draft update(UUID id, long expected, String title, JsonNode data) {
        var current = draft(id, true);
        requireVersion(current, expected);
        var encoded = encode(data);
        var files = validate(current.kind(), data);
        db.sql("""
                UPDATE lesson_fixtures SET title=?,data=CAST(? AS jsonb),draft_version=draft_version+1 WHERE id=?
                """).params(title, encoded, id).update();
        db.sql("DELETE FROM lesson_fixture_draft_assets WHERE fixture_id=?").param(id).update();
        attachDraftFiles(id, files);
        return new Draft(id, current.kind(), title, current.version() + 1, data);
    }

    /** Фиксирует ровно выбранную автором версию и её ready-файлы. */
    @Transactional
    public RevisionRef revise(UUID id, long expected) {
        var draft = draft(id, true);
        requireVersion(draft, expected);
        var already = db.sql("SELECT id FROM lesson_fixture_revisions WHERE fixture_id=? AND draft_version=?")
                .params(id, expected).query(UUID.class).optional();
        if (already.isPresent()) return ref(already.get(), draft);
        var encoded = encode(draft.data());
        var files = validate(draft.kind(), draft.data());
        UUID revision = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_fixture_revisions(id,fixture_id,kind,title,draft_version,data)
                VALUES (?,?,?,?,?,CAST(? AS jsonb))
                """).params(revision, id, draft.kind(), draft.title(), draft.version(), encoded).update();
        for (var asset : files) db.sql("INSERT INTO lesson_fixture_revision_assets(revision_id,asset_id) VALUES (?,?)")
                .params(revision, asset).update();
        return ref(revision, draft);
    }

    /** Читает точную редакцию без подмены её последним черновиком. */
    public Revision revision(UUID id) {
        return db.sql("SELECT " + REVISION_FIELDS + " FROM lesson_fixture_revisions WHERE id=?")
                .param(id).query(this::mapRevision).optional().orElseThrow(LessonProblem::missing);
    }

    private Draft draft(UUID id, boolean lock) {
        return db.sql("SELECT " + DRAFT_FIELDS + " FROM lesson_fixtures WHERE id=?" + (lock ? " FOR UPDATE" : ""))
                .param(id).query((row, index) -> new Draft(row.getObject(1, UUID.class), row.getString(2),
                        row.getString(3), row.getLong(4), decode(row.getString(5)))).optional().orElseThrow(LessonProblem::missing);
    }

    private Revision mapRevision(ResultSet row, int index) throws SQLException {
        return new Revision(row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getString(3),
                row.getString(4), row.getLong(5), decode(row.getString(6)));
    }

    private static RevisionRef ref(UUID id, Draft draft) {
        return new RevisionRef(id, draft.id(), draft.kind(), draft.title(), draft.version());
    }

    private List<UUID> validate(String kind, JsonNode data) {
        var files = schema.validate(kind, data);
        for (var id : files) {
            if (db.sql("SELECT id FROM lesson_assets WHERE id=? AND state='ready' FOR KEY SHARE")
                    .param(id).query(UUID.class).optional().isEmpty()) {
                throw LessonProblem.invalid("data.attachments", "Ссылка на недоступный файл " + id);
            }
            assets.requireReady(id, "image/png", "image/jpeg", "application/pdf", "text/plain");
        }
        return files;
    }

    private void attachDraftFiles(UUID fixture, List<UUID> files) {
        for (var id : files) db.sql("INSERT INTO lesson_fixture_draft_assets(fixture_id,asset_id) VALUES (?,?)")
                .params(fixture, id).update();
    }

    private String encode(JsonNode value) {
        if (value == null || !value.isObject()) throw LessonProblem.invalid("data", "Ожидаются структурированные данные");
        try {
            String result = json.writeValueAsString(value);
            if (result.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
                throw LessonProblem.invalid("data", "Превышен предел данных фикстуры");
            }
            return result;
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Не удалось сохранить фикстуру", error);
        }
    }

    private JsonNode decode(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Некорректный формат сохранённой фикстуры", error);
        }
    }

    private static void requireVersion(Draft draft, long expected) {
        if (draft.version() != expected) throw LessonProblem.conflict("version_conflict", "Черновик фикстуры уже изменился");
    }
}
