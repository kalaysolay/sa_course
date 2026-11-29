package ru.analystgym.admin.web;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.analystgym.content.AssetService;
import ru.analystgym.content.LessonDocuments;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.courses.CourseCommands;
import ru.analystgym.courses.CourseDrafts;
import ru.analystgym.courses.CourseDto;
import ru.analystgym.identity.repo.UserRepository;
import ru.analystgym.identity.security.Roles;

/** Редакционный preview фиксирует показанную версию и ссылки на файлы. */
@Service
public class LessonPreviews implements AssetService.Access {
    private final JdbcClient db;
    private final CourseDrafts drafts;
    private final CourseCommands json;
    private final LessonDocuments documents;
    private final UserRepository users;

    public LessonPreviews(JdbcClient db, CourseDrafts drafts, CourseCommands json, LessonDocuments documents,
                          UserRepository users) {
        this.db = db;
        this.drafts = drafts;
        this.json = json;
        this.documents = documents;
        this.users = users;
    }

    /** Ссылка на независимый снимок. */
    public record Created(UUID id) { }

    /** Берёт метаданные и документ под одной блокировкой версии курса. */
    @Transactional
    public Created create(UUID owner, UUID course, UUID lesson, long version) {
        drafts.lock(course, version);
        var pinned = drafts.pinnedLesson(course, lesson);
        var snapshot = new CourseDto.LessonView(pinned.lesson().title(), documents.publicView(pinned.document()));
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO lesson_author_previews(id,course_id,owner_id,snapshot,document_revision_id)
                VALUES (?,?,?,CAST(? AS jsonb),?)
                """).params(id, course, owner, json.write(snapshot), pinned.revisionId()).update();
        for (var ref : documents.assets(pinned.document())) {
            db.sql("""
                    INSERT INTO lesson_author_preview_assets(preview_id,asset_id)
                    SELECT ?,id FROM lesson_assets WHERE id=? ON CONFLICT DO NOTHING
                    """).params(id, ref.id()).update();
        }
        return new Created(id);
    }

    /** Читает исходный снимок после проверки редакционных прав. */
    public CourseDto.LessonView get(UUID id) {
        return db.sql("SELECT snapshot::text FROM lesson_author_previews WHERE id=?")
                .param(id).query(String.class).optional().map(value -> json.read(value, CourseDto.LessonView.class))
                .orElseThrow(LessonProblem::missing);
    }

    /** Выдаёт рецензенту файл из уже созданного редакционного снимка. */
    @Override
    public boolean canRead(UUID assetId, UUID userId) {
        if (userId == null || !users.findById(userId).map(user -> Roles.REVIEWER.equals(user.getRole())).orElse(false)) {
            return false;
        }
        return db.sql("SELECT EXISTS (SELECT 1 FROM lesson_author_preview_assets WHERE asset_id=?)")
                .param(assetId).query(Boolean.class).single();
    }
}
