package ru.analystgym.courses;

import static ru.analystgym.courses.CourseDto.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.analystgym.content.AssetService;
import ru.analystgym.content.LessonDocuments;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.QuizActivities;
import ru.analystgym.content.RestExercises;
import org.springframework.beans.factory.annotation.Value;

/** Создаёт и читает неизменяемые релизы, проверенные на конкретном снимке курса. */
@Service
public class CourseReleases implements AssetService.Access {
    private final JdbcClient db;
    private final CourseDrafts drafts;
    private final LessonDocuments documents;
    private final AssetService assets;
    private final CourseCommands json;
    private final QuizActivities quizzes;
    private final RestExercises rest;
    private final boolean restAvailable;

    public CourseReleases(JdbcClient db, CourseDrafts drafts, LessonDocuments documents,
                          AssetService assets, CourseCommands json, QuizActivities quizzes, RestExercises rest,
                          @Value("${labs.enabled:false}") boolean labsEnabled,
                          @Value("${labs.rest-enabled:false}") boolean restEnabled) {
        this.db = db;
        this.drafts = drafts;
        this.documents = documents;
        this.assets = assets;
        this.json = json;
        this.quizzes = quizzes;
        this.rest = rest;
        this.restAvailable = labsEnabled && restEnabled;
    }

    /** Проверяет содержание, типы и готовность всех файлов в черновике. */
    @Transactional
    public Preflight preflight(UUID course, long expected) {
        drafts.lock(course, expected);
        Manifest snapshot = snapshot(course, null);
        var errors = validate(snapshot);
        String hash = json.hash(snapshot);
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_preflights(id,course_id,draft_version,snapshot_hash,field_errors)
                VALUES (?,?,?,?,CAST(? AS jsonb))
                """).params(id, course, expected, hash, json.write(errors)).update();
        return preflightView(course, id, expected, hash, errors);
    }

    /** Возвращает результат, привязанный к версии черновика. */
    public Preflight preflightResult(UUID course, UUID id) {
        var row = preflightRow(course, id);
        return preflightView(course, id, row.version(), row.hash(), row.errors());
    }

    /** Публикует ровно проверенный снимок, сохраняя предыдущие релизы. */
    @Transactional
    public Release publish(UUID actor, UUID course, long expected, UUID preflightId) {
        drafts.lock(course, expected);
        var verified = preflightRow(course, preflightId);
        var snapshot = snapshot(course, null);
        if (verified.version() != expected || !verified.hash().equals(json.hash(snapshot))) {
            throw LessonProblem.conflict("preflight_stale", "Проверка относится к другой версии черновика");
        }
        if (!verified.errors().isEmpty()) throw invalidContent(verified.errors());
        var errors = validate(snapshot);
        if (!errors.isEmpty()) throw invalidContent(errors);

        UUID id = UUID.randomUUID();
        var overview = snapshot.overview();
        var manifest = new Manifest(new Overview(course, overview.slug(), id, overview.title(), overview.description(),
                overview.audience(), overview.outcomes(), overview.modules()), snapshot.lessons());
        db.sql("""
                INSERT INTO lesson_releases(id,course_id,number,manifest,created_by)
                SELECT ?,?,COALESCE(max(number),0)+1,CAST(? AS jsonb),? FROM lesson_releases WHERE course_id=?
                """).params(id, course, json.write(manifest), actor, course).update();
        var refs = new LinkedHashMap<UUID, Boolean>();
        for (var lesson : manifest.lessons()) {
            for (var ref : documents.assets(lesson.document())) {
                refs.merge(ref.id(), lesson.lesson().preview(), Boolean::logicalOr);
            }
        }
        refs.forEach((asset, preview) -> db.sql("INSERT INTO lesson_release_assets(release_id,asset_id,preview) VALUES (?,?,?)")
                .params(id, asset, preview).update());
        db.sql("UPDATE lesson_courses SET current_release_id=?,archived=false WHERE id=?").params(id, course).update();
        return release(id);
    }

    /** Снимает текущий курс с витрины, не изменяя содержимое релизов. */
    @Transactional
    public Draft archive(UUID course, long version) {
        drafts.lock(course, version);
        db.sql("UPDATE lesson_courses SET archived=true,draft_version=draft_version+1 WHERE id=?").param(course).update();
        return drafts.get(course);
    }

    /** Закрывает доступ к точному релизу. Исторический снимок сохраняется. */
    @Transactional
    public Release withdraw(UUID id, String reason) {
        db.sql("""
                UPDATE lesson_releases SET withdrawn_at=now(),withdrawal_reason=? WHERE id=? AND withdrawn_at IS NULL
                """).params(reason, id).update();
        return release(id);
    }

    /** История публикаций для редактора. */
    public List<Release> history(UUID course) {
        return db.sql("SELECT " + RELEASE_FIELDS + " FROM lesson_releases WHERE course_id=? ORDER BY number DESC")
                .param(course).query(this::mapRelease).list();
    }

    /** Читает точный релиз для редактора или владельца прохождения. */
    public Release release(UUID id) {
        return db.sql("SELECT " + RELEASE_FIELDS + " FROM lesson_releases WHERE id=?")
                .param(id).query(this::mapRelease).optional().orElseThrow(LessonProblem::missing);
    }

    /** Публичная витрина читает только текущие опубликованные снимки. */
    public List<Overview> catalog(int offset, int limit) {
        return db.sql("""
                SELECT (r.manifest->'overview')::text FROM lesson_courses c JOIN lesson_releases r ON c.current_release_id=r.id
                WHERE NOT c.archived AND r.withdrawn_at IS NULL ORDER BY r.published_at DESC,c.id LIMIT ? OFFSET ?
                """).params(limit, offset).query(String.class).list().stream()
                .map(value -> json.read(value, Overview.class)).toList();
    }

    /** Читает только открытые метаданные, без загрузки тела уроков на витрине. */
    public Overview overview(String address) {
        return db.sql("""
                SELECT (r.manifest->'overview')::text,r.withdrawn_at
                FROM lesson_courses c JOIN lesson_releases r ON c.current_release_id=r.id
                WHERE NOT c.archived AND c.id=?
                """).param(courseId(address)).query((row, i) -> {
                    if (row.getTimestamp(2) != null) throw withdrawn();
                    return json.read(row.getString(1), Overview.class);
                }).optional().orElseThrow(LessonProblem::missing);
    }

    /** Разрешает стабильный UUID, текущий slug и прежние адреса курса. */
    public Manifest current(String address) {
        return db.sql("""
                SELECT r.manifest::text,r.withdrawn_at FROM lesson_courses c JOIN lesson_releases r ON c.current_release_id=r.id
                WHERE NOT c.archived AND c.id=?
                """).param(courseId(address)).query((r, i) -> {
                    if (r.getTimestamp(2) != null) throw withdrawn();
                    return json.read(r.getString(1), Manifest.class);
                }).optional().orElseThrow(LessonProblem::missing);
    }

    /** Возвращает стабильный ID для текущего или исторического адреса. */
    public UUID courseId(String address) {
        try {
            var id = UUID.fromString(address);
            if (id.toString().equalsIgnoreCase(address)) return id;
        } catch (IllegalArgumentException ignored) {
            // Нечисловой адрес проверяется в реестре slug.
        }
        return db.sql("SELECT course_id FROM lesson_course_addresses WHERE slug=?")
                .param(address).query(UUID.class).optional().orElseThrow(LessonProblem::missing);
    }

    /** Читает урок из указанного снимка. */
    public PinnedLesson lesson(Manifest manifest, UUID lesson, boolean previewOnly) {
        return manifest.lessons().stream().filter(item -> item.lesson().id().equals(lesson)
                        && (!previewOnly || item.lesson().preview()))
                .findFirst().orElseThrow(LessonProblem::missing);
    }

    /** Ошибка доступа к отозванному снимку. */
    public static LessonProblem withdrawn() {
        return new LessonProblem(HttpStatus.GONE, "release_withdrawn", "Этот релиз отозван", List.of());
    }

    /** Файлы текущего доступного релиза выдаются по тем же правилам, что и уроки. */
    @Override
    public boolean canRead(UUID assetId, UUID userId) {
        return db.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM lesson_release_assets a JOIN lesson_releases r ON a.release_id=r.id
                    JOIN lesson_courses c ON c.current_release_id=r.id
                    WHERE a.asset_id=? AND r.withdrawn_at IS NULL AND NOT c.archived AND (a.preview OR ?)
                )
                """).params(assetId, userId != null).query(Boolean.class).single();
    }

    private Manifest snapshot(UUID course, UUID release) {
        Draft draft = drafts.get(course);
        var overview = new Overview(course, draft.slug(), release, draft.title(), draft.description(), draft.audience(),
                draft.outcomes(), draft.modules());
        var lessons = draft.modules().stream().flatMap(module -> module.lessons().stream())
                .map(lesson -> drafts.pinnedLesson(course, lesson.id())).toList();
        return new Manifest(overview, lessons);
    }

    private List<LessonProblem.Field> validate(Manifest snapshot) {
        var errors = new ArrayList<LessonProblem.Field>();
        var overview = snapshot.overview();
        if (overview.description().isBlank()) errors.add(new LessonProblem.Field("description", "Добавьте описание курса"));
        if (overview.modules().isEmpty()) errors.add(new LessonProblem.Field("modules", "Добавьте модуль"));
        for (var module : overview.modules()) {
            if (module.lessons().isEmpty()) {
                errors.add(new LessonProblem.Field("modules." + module.id() + ".lessons", "Добавьте урок в модуль"));
            }
        }
        var placements = new java.util.HashSet<UUID>();
        for (var lesson : snapshot.lessons()) {
            var document = lesson.document();
            var path = "lessons." + lesson.lesson().id() + ".document";
            if (document.blocks().isEmpty()) {
                errors.add(new LessonProblem.Field(path + ".blocks", "Добавьте блок в урок"));
            }
            for (int i = 0; i < document.blocks().size(); i++) {
                var block = document.blocks().get(i);
                if (!placements.add(block.id())) {
                    errors.add(new LessonProblem.Field(path + ".blocks", "Идентификатор размещения повторяется в программе"));
                }
                if ("quiz".equals(block.type())) {
                    try {
                        quizzes.getRevision(block.activityRevisionId());
                    } catch (LessonProblem ex) {
                        errors.add(new LessonProblem.Field(path + ".blocks[" + i + "].activityRevisionId",
                                "Редакция теста отсутствует"));
                    }
                }
                if ("lab.rest".equals(block.type()) && (!restAvailable || !rest.verified(block.activityRevisionId()))) {
                    errors.add(new LessonProblem.Field(path + ".blocks[" + i + "].activityRevisionId",
                            restAvailable ? "Сначала выполните эталон REST в предпросмотре" : "REST-рантайм отключён"));
                }
            }
            for (var ref : documents.assets(document)) {
                try {
                    assets.requireReady(ref.id(), ref.types());
                } catch (ResponseStatusException | LessonProblem error) {
                    errors.add(new LessonProblem.Field(path + "." + ref.path(), "Файл отсутствует, не проверен или имеет другой формат"));
                }
            }
        }
        return errors;
    }

    private static final String RELEASE_FIELDS = "id,number,manifest::text,published_at,withdrawn_at,withdrawal_reason";

    private Release mapRelease(java.sql.ResultSet r, int i) throws java.sql.SQLException {
        return new Release(r.getObject(1, UUID.class), r.getLong(2), json.read(r.getString(3), Manifest.class),
                r.getTimestamp(4).toInstant(), r.getTimestamp(5) == null, r.getString(6));
    }

    private Verified preflightRow(UUID course, UUID id) {
        return db.sql("""
                SELECT draft_version,snapshot_hash,field_errors::text FROM lesson_preflights WHERE course_id=? AND id=?
                """).params(course, id).query((r, i) -> new Verified(r.getLong(1), r.getString(2),
                        List.of(json.read(r.getString(3), LessonProblem.Field[].class))))
                .optional().orElseThrow(LessonProblem::missing);
    }

    private static Preflight preflightView(UUID course, UUID id, long version, String hash, List<LessonProblem.Field> errors) {
        return new Preflight(id, errors.isEmpty() ? "passed" : "failed",
                "/api/admin/courses/" + course + "/preflights/" + id, version, hash, errors);
    }

    private static LessonProblem invalidContent(List<LessonProblem.Field> errors) {
        return new LessonProblem(HttpStatus.UNPROCESSABLE_ENTITY, "content_invalid", "Исправьте ошибки публикации", errors);
    }

    private record Verified(long version, String hash, List<LessonProblem.Field> errors) { }
}
