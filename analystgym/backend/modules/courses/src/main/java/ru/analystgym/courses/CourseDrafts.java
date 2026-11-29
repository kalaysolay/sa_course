package ru.analystgym.courses;

import static ru.analystgym.courses.CourseDto.*;

import java.util.Arrays;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.analystgym.content.LessonDocument;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.QuizActivities;
import ru.analystgym.content.RestExercises;

/** Запись программы под блокировкой строки курса и общей версией черновика. */
@Service
public class CourseDrafts {
    private final JdbcClient db;
    private final CourseCommands json;
    private final QuizActivities quizzes;
    private final RestExercises rest;

    public CourseDrafts(JdbcClient db, CourseCommands json, QuizActivities quizzes, RestExercises rest) {
        this.db = db;
        this.json = json;
        this.quizzes = quizzes;
        this.rest = rest;
    }

    /** Данные формы создания и настроек курса. */
    public record Metadata(String slug, String title, String description, String audience, List<String> outcomes) { }
    /** Данные формы создания и настроек урока. */
    public record LessonSettings(String title, String objective, int durationMinutes, boolean preview) { }
    /** Версия агрегата и документ урока прочитаны в одном снимке. */
    public record DocumentResult(long version, LessonDocument document) { }
    /** Место использования версии задания в редактируемой программе. */
    public record ActivityUsage(UUID courseId, String courseTitle, UUID lessonId, String lessonTitle,
                                UUID placementId, UUID revisionId) { }

    /** Находит закреплённые размещения всех версий задания в черновиках. */
    public List<ActivityUsage> activityUsages(UUID activityId, int offset, int pageSize) {
        return db.sql("""
                SELECT c.id,c.title,e.id,e.title,blocks.node->>'id',r.id
                FROM lesson_program_entries e JOIN lesson_courses c ON c.id=e.course_id
                JOIN lesson_documents d ON d.id=e.document_id
                CROSS JOIN LATERAL jsonb_array_elements(d.document->'blocks') AS blocks(node)
                JOIN lesson_activity_revisions r ON r.id::text=blocks.node->>'activityRevisionId'
                WHERE r.activity_id=?
                ORDER BY c.title,c.id,e.position,e.id,blocks.node->>'id' LIMIT ? OFFSET ?
                """).params(activityId, pageSize, offset).query((row, i) -> new ActivityUsage(row.getObject(1, UUID.class),
                        row.getString(2), row.getObject(3, UUID.class), row.getString(4),
                        UUID.fromString(row.getString(5)), row.getObject(6, UUID.class))).list();
    }

    /** Список курсов для редактора. */
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public List<Draft> list(int offset, int limit) {
        return db.sql("SELECT id FROM lesson_courses ORDER BY created_at DESC, id LIMIT ? OFFSET ?")
                .params(limit, offset).query(UUID.class).list().stream().map(this::get).toList();
    }

    /** Текущий черновик и его упорядоченная программа. */
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Draft get(UUID id) {
        var row = db.sql("""
                SELECT id, slug, draft_version, title, description, audience, outcomes::text, current_release_id, archived
                FROM lesson_courses WHERE id=?
                """).param(id).query((r, i) -> new Draft(id, r.getString("slug"), r.getLong("draft_version"),
                        r.getString("title"), r.getString("description"), r.getString("audience"),
                        Arrays.asList(json.read(r.getString("outcomes"), String[].class)), List.of(),
                        r.getObject("current_release_id", UUID.class), r.getBoolean("archived")))
                .optional().orElseThrow(LessonProblem::missing);
        var modules = db.sql("SELECT id, title FROM lesson_modules WHERE course_id=? ORDER BY position")
                .param(id).query((r, i) -> new CourseDto.Module(r.getObject("id", UUID.class), r.getString("title"), List.of())).list();
        var lessons = db.sql("""
                SELECT module_id,id,title,objective,duration_minutes,preview
                FROM lesson_program_entries WHERE course_id=? ORDER BY position
                """).param(id).query((r, i) -> new Row(r.getObject("module_id", UUID.class),
                        new Lesson(r.getObject("id", UUID.class), r.getString("title"), r.getString("objective"),
                                r.getInt("duration_minutes"), r.getBoolean("preview")))).list();
        var program = modules.stream().map(module -> new CourseDto.Module(module.id(), module.title(), lessons.stream()
                .filter(lesson -> lesson.moduleId().equals(module.id())).map(Row::lesson).toList())).toList();
        return new Draft(id, row.slug(), row.version(), row.title(), row.description(), row.audience(), row.outcomes(),
                program, row.currentReleaseId(), row.archived());
    }

    /** Создаёт пустую программу с уникальным адресом. */
    @Transactional
    public Draft create(Metadata meta) {
        UUID id = UUID.randomUUID();
        try {
            db.sql("""
                    INSERT INTO lesson_courses(id,slug,title,description,audience,outcomes)
                    VALUES (?,?,?,?,?,CAST(? AS jsonb))
                    """).params(id, meta.slug(), meta.title(), meta.description(), meta.audience(), json.write(meta.outcomes())).update();
            reserveAddress(id, meta.slug());
        } catch (DuplicateKeyException e) {
            throw duplicateAddress();
        }
        return get(id);
    }

    /** Переименование сохраняет ранее занятые адреса этого курса. */
    @Transactional
    public Draft update(UUID id, long version, Metadata meta) {
        lock(id, version);
        reserveAddress(id, meta.slug());
        db.sql("""
                UPDATE lesson_courses SET slug=?,title=?,description=?,audience=?,outcomes=CAST(? AS jsonb)
                WHERE id=?
                """).params(meta.slug(), meta.title(), meta.description(), meta.audience(), json.write(meta.outcomes()), id).update();
        return increment(id);
    }

    /** Вставляет пустой модуль на указанную позицию. */
    @Transactional
    public Draft addModule(UUID id, long version, String title, int position) {
        lock(id, version);
        insertModule(id, title, position);
        return increment(id);
    }

    /** Меняет заголовок существующего модуля. */
    @Transactional
    public Draft renameModule(UUID id, long version, UUID module, String title) {
        lock(id, version);
        changed(db.sql("UPDATE lesson_modules SET title=? WHERE id=? AND course_id=?")
                .params(title, module, id).update());
        return increment(id);
    }

    /** Удаление из черновика требует подтверждения текущего состава модуля. */
    @Transactional
    public void removeModule(UUID id, long version, UUID moduleId, List<UUID> lessonIds) {
        lock(id, version);
        var modules = get(id).modules();
        var target = modules.stream().filter(module -> module.id().equals(moduleId)).findFirst().orElseThrow(LessonProblem::missing);
        if (!target.lessons().stream().map(Lesson::id).toList().equals(lessonIds)) {
            throw LessonProblem.invalid("lessonIds", "Подтвердите текущий список уроков модуля");
        }
        db.sql("DELETE FROM lesson_program_entries WHERE module_id=?").param(moduleId).update();
        db.sql("DELETE FROM lesson_modules WHERE id=?").param(moduleId).update();
        db.sql("UPDATE lesson_modules SET position=position-1 WHERE course_id=? AND position>?")
                .params(id, modules.indexOf(target)).update();
        increment(id);
    }

    /** Добавляет урок с пустым документом. */
    @Transactional
    public Draft addLesson(UUID id, long version, UUID module, int position, LessonSettings settings) {
        lock(id, version);
        UUID lesson = UUID.randomUUID();
        insertLesson(id, module, position, lesson, settings, new LessonDocument(1, lesson, List.of()));
        return increment(id);
    }

    /** Меняет настройки урока без изменения его ID и документа. */
    @Transactional
    public Draft updateLesson(UUID id, long version, UUID lesson, LessonSettings settings) {
        lock(id, version);
        changed(db.sql("""
                UPDATE lesson_program_entries SET title=?,objective=?,duration_minutes=?,preview=? WHERE course_id=? AND id=?
                """).params(settings.title(), settings.objective(), settings.durationMinutes(), settings.preview(), id, lesson).update());
        return increment(id);
    }

    /** Убирает урок из программы, оставляя редакции опубликованных документов. */
    @Transactional
    public void removeLesson(UUID id, long version, UUID lesson) {
        lock(id, version);
        var removed = db.sql("""
                DELETE FROM lesson_program_entries WHERE course_id=? AND id=? RETURNING module_id,position
                """).params(id, lesson).query((r, i) -> new Removed(r.getObject(1, UUID.class), r.getInt(2)))
                .optional().orElseThrow(LessonProblem::missing);
        db.sql("UPDATE lesson_program_entries SET position=position-1 WHERE module_id=? AND position>?")
                .params(removed.moduleId(), removed.position()).update();
        increment(id);
    }

    /** Копирует урок с новым ID урока и всех его размещений. */
    @Transactional
    public Draft cloneLesson(UUID id, long version, UUID source, UUID module, int position, String mode) {
        lock(id, version);
        var pinned = pinnedLesson(id, source);
        UUID lesson = UUID.randomUUID();
        insertLesson(id, module, position, lesson, settings(pinned.lesson()), pinned.document().copyTo(lesson, copyActivities(mode)));
        return increment(id);
    }

    /** Копирует текущий черновик курса без истории публикации. */
    @Transactional
    public Draft cloneCourse(UUID id, long version, String slug, String title, String mode) {
        lock(id, version);
        Draft source = get(id);
        var copy = create(new Metadata(slug, title == null ? source.title() : title, source.description(),
                source.audience(), source.outcomes()));
        int modulePosition = 0;
        var activities = copyActivities(mode);
        for (var module : source.modules()) {
            UUID target = insertModule(copy.id(), module.title(), modulePosition++);
            int lessonPosition = 0;
            for (var lesson : module.lessons()) {
                UUID lessonId = UUID.randomUUID();
                var document = pinnedLesson(id, lesson.id()).document().copyTo(lessonId, activities);
                insertLesson(copy.id(), target, lessonPosition++, lessonId, settings(lesson), document);
            }
        }
        return get(copy.id());
    }

    private java.util.function.UnaryOperator<UUID> copyActivities(String mode) {
        var copies = new HashMap<UUID, UUID>();
        return id -> {
            if ("reuse".equals(mode)) return id;
            if ("copy".equals(mode)) return copies.computeIfAbsent(id, source -> rest.isRestRevision(source)
                    ? rest.copyRevision(source).id() : quizzes.copyRevision(source).id());
            throw LessonProblem.invalid("activityMode", "Укажите, скопировать задания или сохранить их редакции");
        };
    }

    /** Применяет полный порядок с переносом уроков только внутри курса. */
    @Transactional
    public Draft order(UUID id, long version, List<ModuleOrder> order) {
        lock(id, version);
        var program = get(id).modules();
        requireSameIds(program.stream().map(CourseDto.Module::id).toList(), order.stream().map(ModuleOrder::id).toList(), "modules");
        requireSameIds(program.stream().flatMap(module -> module.lessons().stream()).map(Lesson::id).toList(),
                order.stream().flatMap(module -> module.lessonIds().stream()).toList(), "modules.lessonIds");
        for (int i = 0; i < order.size(); i++) {
            var module = order.get(i);
            db.sql("UPDATE lesson_modules SET position=? WHERE id=?").params(i, module.id()).update();
            for (int j = 0; j < module.lessonIds().size(); j++) {
                db.sql("UPDATE lesson_program_entries SET module_id=?,position=? WHERE id=?")
                        .params(module.id(), j, module.lessonIds().get(j)).update();
            }
        }
        return increment(id);
    }

    /** Сохраняет следующую редакцию документа. Снимки продолжают ссылаться на старую. */
    @Transactional
    public DocumentResult saveDocument(UUID id, long version, LessonDocument document) {
        lock(id, version);
        UUID revision = insertDocument(id, document);
        changed(db.sql("UPDATE lesson_program_entries SET document_id=? WHERE course_id=? AND id=?")
                .params(revision, id, document.lessonId()).update());
        return new DocumentResult(increment(id).version(), document);
    }

    /** Возвращает редактируемый документ и версию для следующего сохранения. */
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public DocumentResult document(UUID id, UUID lesson) {
        return new DocumentResult(version(id, false), pinnedLesson(id, lesson).document());
    }

    /** Блокирует курс и сопоставляет клиентскую версию с сохранённой. */
    public void lock(UUID id, long expected) {
        if (version(id, true) != expected) {
            throw LessonProblem.conflict("version_conflict", "Черновик изменился. Сохраните свою копию и загрузите новую версию");
        }
    }

    /** Читает документ и метаданные для подготовки снимка. */
    public PinnedLesson pinnedLesson(UUID course, UUID lesson) {
        return db.sql("""
                SELECT l.*, d.document::text AS document
                FROM lesson_program_entries l JOIN lesson_documents d ON d.id=l.document_id
                WHERE l.course_id=? AND l.id=?
                """).params(course, lesson).query((r, i) -> new PinnedLesson(r.getObject("document_id", UUID.class),
                        new Lesson(lesson, r.getString("title"), r.getString("objective"), r.getInt("duration_minutes"),
                                r.getBoolean("preview")), json.read(r.getString("document"), LessonDocument.class)))
                .optional().orElseThrow(LessonProblem::missing);
    }

    private long version(UUID course, boolean lock) {
        return db.sql("SELECT draft_version FROM lesson_courses WHERE id=?" + (lock ? " FOR UPDATE" : ""))
                .param(course).query(Long.class).optional().orElseThrow(LessonProblem::missing);
    }

    private Draft increment(UUID course) {
        db.sql("UPDATE lesson_courses SET draft_version=draft_version+1 WHERE id=?").param(course).update();
        return get(course);
    }

    private void reserveAddress(UUID course, String slug) {
        int inserted = db.sql("INSERT INTO lesson_course_addresses(slug,course_id) VALUES (?,?) ON CONFLICT DO NOTHING")
                .params(slug, course).update();
        if (inserted == 0 && !course.equals(db.sql("SELECT course_id FROM lesson_course_addresses WHERE slug=?")
                .param(slug).query(UUID.class).single())) throw duplicateAddress();
    }

    private static LessonProblem duplicateAddress() {
        return LessonProblem.conflict("slug_conflict", "Адрес курса уже используется");
    }

    private UUID insertModule(UUID id, String title, int position) {
        var size = db.sql("SELECT count(*) FROM lesson_modules WHERE course_id=?").param(id).query(Integer.class).single();
        checkPosition(position, size);
        db.sql("UPDATE lesson_modules SET position=position+1 WHERE course_id=? AND position>=?").params(id, position).update();
        UUID module = UUID.randomUUID();
        db.sql("INSERT INTO lesson_modules(id,course_id,title,position) VALUES (?,?,?,?)")
                .params(module, id, title, position).update();
        return module;
    }

    private void insertLesson(UUID course, UUID module, int position, UUID lesson,
                              LessonSettings settings, LessonDocument document) {
        if (db.sql("SELECT id FROM lesson_modules WHERE course_id=? AND id=?")
                .params(course, module).query(UUID.class).optional().isEmpty()) throw LessonProblem.missing();
        var size = db.sql("SELECT count(*) FROM lesson_program_entries WHERE module_id=?").param(module).query(Integer.class).single();
        checkPosition(position, size);
        db.sql("UPDATE lesson_program_entries SET position=position+1 WHERE module_id=? AND position>=?")
                .params(module, position).update();
        UUID revision = insertDocument(course, document);
        db.sql("""
                INSERT INTO lesson_program_entries(id,course_id,module_id,title,objective,duration_minutes,preview,position,document_id)
                VALUES (?,?,?,?,?,?,?,?,?)
                """).params(lesson, course, module, settings.title(), settings.objective(), settings.durationMinutes(),
                settings.preview(), position, revision).update();
    }

    private UUID insertDocument(UUID course, LessonDocument document) {
        UUID revision = UUID.randomUUID();
        db.sql("INSERT INTO lesson_documents(id,course_id,lesson_id,document) VALUES (?,?,?,CAST(? AS jsonb))")
                .params(revision, course, document.lessonId(), json.write(document)).update();
        return revision;
    }

    private static void checkPosition(int position, int size) {
        if (position < 0 || position > size) throw LessonProblem.invalid("position", "Позиция за пределами списка");
    }

    private static LessonSettings settings(Lesson lesson) {
        return new LessonSettings(lesson.title(), lesson.objective(), lesson.durationMinutes(), lesson.preview());
    }

    private static void requireSameIds(List<UUID> expected, List<UUID> provided, String path) {
        if (expected.size() != provided.size() || !new HashSet<>(expected).equals(new HashSet<>(provided))) {
            throw LessonProblem.invalid(path, "Укажите все текущие идентификаторы по одному разу");
        }
    }

    private static void changed(int count) {
        if (count != 1) throw LessonProblem.missing();
    }

    private record Row(UUID moduleId, Lesson lesson) { }
    private record Removed(UUID moduleId, int position) { }
}
