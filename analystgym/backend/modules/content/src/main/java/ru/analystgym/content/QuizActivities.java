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

/** Черновики тестов и закрепляемые редакции библиотеки. */
@Service
public class QuizActivities {
    private final JdbcClient db;
    private final ObjectMapper json;
    private final QuizSchema schema;
    private final int maxQuizBytes;

    /** Подключает хранилище версий и ограничение на размер определения. */
    public QuizActivities(JdbcClient db, ObjectMapper json, QuizSchema schema,
                          @Value("${content.quizzes.max-quiz-bytes:524288}") int maxQuizBytes) {
        if (maxQuizBytes < 1) {
            throw new IllegalArgumentException("Предел content.quizzes.max-quiz-bytes должен быть положительным");
        }
        this.db = db;
        this.json = json;
        this.schema = schema;
        this.maxQuizBytes = maxQuizBytes;
    }

    /** Авторский черновик. Версия принадлежит заданию независимо от черновиков курсов. */
    public record Draft(UUID id, String kind, long version, QuizDefinition authorConfig) {
        /** Метаданные для библиотеки и результата создания. */
        public Summary summary() {
            return new Summary(id, kind, version, authorConfig.title(), null);
        }
    }

    /** Метаданные для списка и ссылка на последнюю зафиксированную редакцию. */
    public record Summary(UUID id, String kind, long version, String title, UUID revisionId) {
    }

    /** Внутренняя неизменяемая редакция, не выдаётся ученическому API целиком. */
    public record Revision(UUID id, UUID activityId, long version, QuizDefinition authorConfig) {
        /** Безопасное представление вопроса для ученика или гостевого превью. */
        public QuizDefinition.PublicQuiz publicQuiz() {
            return authorConfig.publicQuiz();
        }

        /** Идентификаторы, достаточные для привязки редакции к размещению. */
        public RevisionRef ref() {
            return new RevisionRef(id, activityId, version, "quiz");
        }
    }

    /** Результат успешной фиксации, сохраняемый в журнале идемпотентности. */
    public record RevisionRef(UUID id, UUID activityId, long version, String kind) {
    }

    /** Возвращает страницу библиотеки без текстов правильных вариантов и объяснений. */
    public List<Summary> list(int offset, int pageSize) {
        return db.sql("""
                SELECT a.id, a.draft_version, a.author_config->>'title' AS title,
                    (SELECT r.id FROM lesson_activity_revisions r WHERE r.activity_id=a.id
                     ORDER BY r.draft_version DESC LIMIT 1) AS revision_id
                FROM lesson_activities a WHERE a.kind='quiz'
                ORDER BY a.created_at DESC, a.id
                LIMIT ? OFFSET ?
                """).params(pageSize, offset).query((row, index) ->
                new Summary(row.getObject("id", UUID.class), "quiz", row.getLong("draft_version"),
                        row.getString("title"), row.getObject("revision_id", UUID.class))).list();
    }

    /** Создаёт самостоятельный черновик теста. */
    @Transactional
    public Draft create(JsonNode authorConfig) {
        return insertDraft(schema.parseDraft(authorConfig));
    }

    /** Копирует pinned-определение в новый черновик библиотеки. */
    @Transactional
    public Draft copyDraft(UUID sourceRevision) {
        return insertDraft(getRevision(sourceRevision).authorConfig());
    }

    /** Создаёт независимое задание и закрепляет копию его первой редакции. */
    @Transactional
    public Revision copyRevision(UUID sourceRevision) {
        var draft = copyDraft(sourceRevision);
        return insertRevision(draft);
    }

    /** Возвращает актуальный черновик с закрытыми настройками автора. */
    public Draft getDraft(UUID id) {
        return loadDraft(id, false);
    }

    /** Сохраняет новую версию при совпадении ожидаемой версии. */
    @Transactional
    public Draft update(UUID id, long expectedVersion, JsonNode authorConfig) {
        var config = schema.parseDraft(authorConfig);
        int updated = db.sql("""
                UPDATE lesson_activities SET author_config=CAST(? AS jsonb), draft_version=draft_version+1
                WHERE id=? AND kind='quiz' AND draft_version=?
                """).params(encode(config), id, expectedVersion).update();
        if (updated != 1) {
            getDraft(id);
            throw LessonProblem.conflict("version_conflict", "Версия задания изменилась");
        }
        return new Draft(id, "quiz", expectedVersion + 1, config);
    }

    /** Закрепляет текущий валидный снимок. Для той же версии повторно отдаёт прежнюю редакцию. */
    @Transactional
    public Revision revise(UUID id, long expectedVersion) {
        var draft = loadDraft(id, true);
        requireVersion(draft, expectedVersion);
        var existing = db.sql("""
                SELECT id, activity_id, draft_version, author_config::text FROM lesson_activity_revisions
                WHERE activity_id=? AND draft_version=? AND kind='quiz'
                """).params(id, expectedVersion).query(this::revision).optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        schema.requireComplete(draft.authorConfig());
        return insertRevision(draft);
    }

    /** Читает точную редакцию по UUID. Новейшая версия черновика не участвует. */
    public Revision getRevision(UUID id) {
        return db.sql("""
                SELECT id, activity_id, draft_version, author_config::text FROM lesson_activity_revisions
                WHERE id=? AND kind='quiz'
                """).param(id).query(this::revision).optional().orElseThrow(LessonProblem::missing);
    }

    private Draft insertDraft(QuizDefinition config) {
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_activities(id,kind,author_config) VALUES (?,'quiz',CAST(? AS jsonb))
                """).params(id, encode(config)).update();
        return new Draft(id, "quiz", 0, config);
    }

    private Revision insertRevision(Draft draft) {
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
                VALUES (?,?,'quiz',?,CAST(? AS jsonb))
                """).params(id, draft.id(), draft.version(), encode(draft.authorConfig())).update();
        return new Revision(id, draft.id(), draft.version(), draft.authorConfig());
    }

    private Draft loadDraft(UUID id, boolean lock) {
        String sql = """
                SELECT id, draft_version, author_config::text FROM lesson_activities WHERE id=? AND kind='quiz'
                """;
        return db.sql(lock ? sql + " FOR UPDATE" : sql).param(id).query((row, index) ->
                new Draft(row.getObject("id", UUID.class), "quiz", row.getLong("draft_version"),
                        decode(row.getString("author_config")))).optional().orElseThrow(LessonProblem::missing);
    }

    private Revision revision(ResultSet row, int index) throws SQLException {
        return new Revision(row.getObject("id", UUID.class), row.getObject("activity_id", UUID.class),
                row.getLong("draft_version"), decode(row.getString("author_config")));
    }

    private static void requireVersion(Draft draft, long expectedVersion) {
        if (expectedVersion != draft.version()) {
            throw LessonProblem.conflict("version_conflict", "Версия задания изменилась");
        }
    }

    private String encode(QuizDefinition config) {
        try {
            byte[] value = json.writeValueAsBytes(config);
            if (value.length > maxQuizBytes) {
                throw LessonProblem.invalid("authorConfig", "Превышен размер теста " + maxQuizBytes + " байт");
            }
            return new String(value, StandardCharsets.UTF_8);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Не удалось записать настройки теста", ex);
        }
    }

    private QuizDefinition decode(String value) {
        try {
            return json.readValue(value, QuizDefinition.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Не удалось прочитать сохранённые настройки теста", ex);
        }
    }
}
