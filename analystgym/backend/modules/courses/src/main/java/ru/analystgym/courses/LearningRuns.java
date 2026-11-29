package ru.analystgym.courses;

import static ru.analystgym.courses.CourseDto.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.analystgym.content.AssetService;
import ru.analystgym.content.LessonDocument;
import ru.analystgym.content.LessonProblem;

/** Прохождение закрепляет выпущенную редакцию курса и принадлежит ровно одному ученику. */
@Service
public class LearningRuns implements AssetService.Access {
    private final JdbcClient db;
    private final CourseReleases releases;

    public LearningRuns(JdbcClient db, CourseReleases releases) {
        this.db = db;
        this.releases = releases;
    }

    /** Запись о начале или продолжении прохождения. */
    public record Run(UUID id, UUID courseId, UUID releaseId, int sequence, boolean active, long version, Instant startedAt) { }
    /** Прогресс урока в навигации. */
    public record LessonStatus(UUID lessonId, boolean readAcknowledged, boolean completed) { }
    /** Прогресс конкретного размещения. */
    public record PlacementStatus(UUID placementId, boolean passed, boolean waived, String status, String lastOutcome) { }
    /** Панель прохождения с закреплённой программой. */
    public record RunView(UUID id, Overview overview, List<LessonStatus> lessons, boolean completed,
                          UUID resumeLessonId, boolean active, long version) { }
    /** Контекст действия определяется только из сохранённого прохождения. */
    public record Context(Run run, PinnedLesson lesson, LessonDocument.Block block) { }
    /** Открытый результат урока и статусы его размещений. */
    public record LessonProgress(PinnedLesson lesson, boolean readAcknowledged, boolean completed,
                                 List<PlacementStatus> placements) { }

    /** Начинает текущий релиз или возвращает активное прохождение, включая старый релиз. */
    @Transactional
    public Run enroll(UUID owner, String address) {
        UUID course = releases.courseId(address);
        lockCourse(course);
        var existing = active(owner, course);
        if (existing.isPresent()) {
            ensureAvailable(existing.get());
            return existing.get();
        }
        return insert(owner, course, releases.current(course.toString()).overview().releaseId(), 1);
    }

    /** Создаёт отдельное прохождение текущего релиза и закрывает прежнее для новых ответов. */
    @Transactional
    public Run repeat(UUID owner, UUID run, long expected) {
        var previous = owned(owner, run);
        lockCourse(previous.courseId());
        previous = owned(owner, run);
        if (!previous.active() || previous.version() != expected) {
            throw LessonProblem.conflict("version_conflict", "Активное прохождение уже изменилось");
        }
        var current = releases.current(previous.courseId().toString()).overview();
        db.sql("UPDATE learning_runs SET active=false,version=version+1 WHERE id=?").param(run).update();
        return insert(owner, previous.courseId(), current.releaseId(), previous.sequence() + 1);
    }

    /** Возвращает прохождение, если запрос сделал владелец. */
    public Run owned(UUID owner, UUID run) {
        return db.sql("SELECT * FROM learning_runs WHERE id=? AND owner_id=?").params(run, owner)
                .query(this::mapRun).optional().orElseThrow(LessonProblem::missing);
    }

    /** Возвращает контекст блока, повторно проверяя владельца, релиз и waiver. */
    public Context context(UUID owner, UUID runId, UUID placement, boolean checking) {
        var run = owned(owner, runId);
        if (checking) {
            db.sql("SELECT id FROM learning_runs WHERE id=? FOR NO KEY UPDATE").param(runId).query(UUID.class).single();
            run = owned(owner, runId);
            if (!run.active()) throw LessonProblem.conflict("run_inactive", "Это прохождение доступно для чтения");
        }
        for (var lesson : ensureAvailable(run).lessons()) {
            for (var block : lesson.document().blocks()) {
                if (block.id().equals(placement)) {
                    if (checking && isWaived(run.releaseId(), placement)) {
                        throw LessonProblem.conflict("placement_waived", "Автор исключил это упражнение из проверок");
                    }
                    return new Context(run, lesson, block);
                }
            }
        }
        throw LessonProblem.missing();
    }

    /** Сводка программы и прогресс, рассчитанные из одного снимка БД. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RunView view(UUID owner, UUID runId) {
        var run = owned(owner, runId);
        var manifest = ensureAvailable(run);
        var state = state(run);
        var lessons = manifest.lessons().stream().map(lesson -> {
            var progress = state.progress(lesson);
            return new LessonStatus(lesson.lesson().id(), progress.readAcknowledged(), progress.completed());
        }).toList();
        var next = lessons.stream().filter(lesson -> !lesson.completed()).findFirst().orElse(lessons.getFirst());
        return new RunView(run.id(), manifest.overview(), lessons, lessons.stream().allMatch(LessonStatus::completed),
                next.lessonId(), run.active(), run.version());
    }

    /** Документ закреплённого урока и рассчитанный прогресс. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LessonProgress lesson(UUID owner, UUID runId, UUID lessonId) {
        var run = owned(owner, runId);
        var lesson = releases.lesson(ensureAvailable(run), lessonId, false);
        return state(run).progress(lesson);
    }

    /** Ручное подтверждение чтения не стирает проверки и черновики. */
    @Transactional
    public LessonStatus acknowledge(UUID owner, UUID runId, UUID lessonId, boolean read) {
        var run = owned(owner, runId);
        var lesson = releases.lesson(ensureAvailable(run), lessonId, false);
        db.sql("""
                INSERT INTO learning_lesson_read(run_id,lesson_id,acknowledged) VALUES (?,?,?)
                ON CONFLICT (run_id,lesson_id) DO UPDATE SET acknowledged=excluded.acknowledged
                """).params(runId, lessonId, read).update();
        var progress = state(run).progress(lesson);
        return new LessonStatus(lessonId, progress.readAcknowledged(), progress.completed());
    }

    /** Исключение действует только для обязательного размещения конкретного релиза. */
    @Transactional
    public Waiver waive(UUID actor, UUID release, UUID placement, String reason) {
        var manifest = releases.release(release).manifest();
        boolean required = manifest.lessons().stream().flatMap(lesson -> lesson.document().blocks().stream())
                .anyMatch(block -> block.id().equals(placement) && Boolean.TRUE.equals(block.required()));
        if (!required) throw LessonProblem.invalid("placementId", "Укажите обязательное размещение опубликованного урока");
        if (db.sql("""
                INSERT INTO learning_release_waivers(release_id,placement_id,actor_id,reason) VALUES (?,?,?,?)
                ON CONFLICT DO NOTHING
                """).params(release, placement, actor, reason).update() == 0) {
            throw LessonProblem.conflict("waiver_exists", "Это размещение уже исключено");
        }
        return new Waiver(release, placement, reason);
    }

    /** Данные подтверждённого исключения. */
    public record Waiver(UUID releaseId, UUID placementId, String reason) { }

    /** Медиа ранее начатых релизов остаётся доступным их владельцам. */
    @Override
    public boolean canRead(UUID asset, UUID user) {
        if (user == null) return false;
        return db.sql("""
                SELECT EXISTS (SELECT 1 FROM learning_runs e JOIN lesson_releases r ON r.id=e.release_id
                    JOIN lesson_release_assets a ON a.release_id=r.id
                    WHERE a.asset_id=? AND e.owner_id=? AND r.withdrawn_at IS NULL)
                """).params(asset, user).query(Boolean.class).single();
    }

    private ProgressState state(Run run) {
        var reads = db.sql("SELECT lesson_id FROM learning_lesson_read WHERE run_id=? AND acknowledged")
                .param(run.id()).query(UUID.class).set();
        var waivers = db.sql("SELECT placement_id FROM learning_release_waivers WHERE release_id=?")
                .param(run.releaseId()).query(UUID.class).set();
        var placements = new HashMap<UUID, PlacementStatus>();
        db.sql("""
                SELECT placement_id, first_passed_at IS NOT NULL, last_outcome
                FROM learning_placement_progress WHERE run_id=?
                """).param(run.id()).query((row, index) -> {
                    UUID id = row.getObject(1, UUID.class);
                    boolean passed = row.getBoolean(2);
                    return new PlacementStatus(id, passed, waivers.contains(id),
                            passed ? "passed" : "in_progress", row.getString(3));
                }).list().forEach(status -> placements.put(status.placementId(), status));
        return new ProgressState(reads, waivers, placements);
    }

    private boolean isWaived(UUID release, UUID placement) {
        return db.sql("SELECT EXISTS (SELECT 1 FROM learning_release_waivers WHERE release_id=? AND placement_id=?)")
                .params(release, placement).query(Boolean.class).single();
    }

    private Manifest ensureAvailable(Run run) {
        var release = releases.release(run.releaseId());
        if (!release.available()) throw CourseReleases.withdrawn();
        return release.manifest();
    }

    private java.util.Optional<Run> active(UUID owner, UUID course) {
        return db.sql("SELECT * FROM learning_runs WHERE owner_id=? AND course_id=? AND active").params(owner, course)
                .query(this::mapRun).optional();
    }

    private void lockCourse(UUID course) {
        db.sql("SELECT id FROM lesson_courses WHERE id=? FOR UPDATE").param(course).query(UUID.class)
                .optional().orElseThrow(LessonProblem::missing);
    }

    private Run insert(UUID owner, UUID course, UUID release, int sequence) {
        UUID id = UUID.randomUUID();
        return db.sql("""
                INSERT INTO learning_runs(id,owner_id,course_id,release_id,sequence) VALUES (?,?,?,?,?) RETURNING *
                """).params(id, owner, course, release, sequence).query(this::mapRun).single();
    }

    private Run mapRun(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Run(row.getObject("id", UUID.class), row.getObject("course_id", UUID.class),
                row.getObject("release_id", UUID.class), row.getInt("sequence"), row.getBoolean("active"),
                row.getLong("version"), row.getTimestamp("started_at").toInstant());
    }

    private record ProgressState(java.util.Set<UUID> reads, java.util.Set<UUID> waivers,
                                 java.util.Map<UUID, PlacementStatus> placements) {
        LessonProgress progress(PinnedLesson lesson) {
            boolean read = reads.contains(lesson.lesson().id());
            var statuses = lesson.document().blocks().stream().filter(block -> block.activityRevisionId() != null)
                    .map(block -> placements.getOrDefault(block.id(),
                            new PlacementStatus(block.id(), false, waivers.contains(block.id()), "not_started", null)))
                    .toList();
            var required = lesson.document().blocks().stream().filter(block -> Boolean.TRUE.equals(block.required()))
                    .map(LessonDocument.Block::id).collect(java.util.stream.Collectors.toSet());
            boolean completed = read && statuses.stream().filter(status -> required.contains(status.placementId()))
                    .allMatch(status -> status.passed() || status.waived());
            return new LessonProgress(lesson, read, completed, statuses);
        }
    }
}
