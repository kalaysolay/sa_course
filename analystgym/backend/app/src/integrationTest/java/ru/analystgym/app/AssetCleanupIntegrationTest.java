package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.analystgym.content.AssetCleanup;
import ru.analystgym.identity.security.Roles;

/** Очистка и закрепление файлов через реальную PostgreSQL и редакторский API. */
@Testcontainers
class AssetCleanupIntegrationTest extends InteractiveLessonHttpTest {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired AssetCleanup cleanup;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
        properties.add("content.assets.cleanup-batch-size", () -> "2");
    }

    /** Уроки и фикстуры удерживают старые файлы, а несохранённые загрузки получают время на правку. */
    @Test
    void preservesDraftPreviewAndReleasedMediaWhileCollectingBoundedBatches() throws Exception {
        var setup = setup();
        UUID releaseAsset = uploadText(setup.author());
        UUID previewAsset = uploadText(setup.author());
        UUID draftAsset = uploadText(setup.author());
        UUID fixtureDraftAsset = uploadText(setup.author());
        UUID fixtureRevisionAsset = uploadText(setup.author());
        UUID youngOrphan = uploadText(setup.author());
        UUID firstOrphan = uploadText(setup.author());
        UUID secondOrphan = uploadText(setup.author());
        UUID thirdOrphan = uploadText(setup.author());
        UUID failed = UUID.randomUUID();
        db.update("""
                INSERT INTO lesson_assets(id,size_bytes,state,failure_code)
                VALUES (?,0,'failed','empty_asset')
                """, failed);

        var releaseDoc = save(setup, setup.version(), releaseAsset);
        var checked = preflight(setup.author(), setup.coursePath(), version(releaseDoc));
        assertThat(text(checked, "status")).isEqualTo("passed");
        create(setup.author(), setup.coursePath() + "/releases",
                Map.of("expectedDraftVersion", version(releaseDoc), "preflightId", text(checked, "id")));
        var previewDoc = save(setup, version(releaseDoc), previewAsset);
        create(setup.author(), "/api/admin/previews",
                Map.of("expectedVersion", version(previewDoc), "courseId", setup.courseId(), "lessonId", setup.lessonId()));
        save(setup, version(previewDoc), draftAsset);
        pinFixtureAssets(fixtureDraftAsset, fixtureRevisionAsset);

        var expired = List.of(releaseAsset, previewAsset, draftAsset, fixtureDraftAsset, fixtureRevisionAsset,
                firstOrphan, secondOrphan, thirdOrphan, failed);
        expired.forEach(this::age);

        assertThat(cleanup.removeExpired()).isEqualTo(2);
        assertThat(cleanup.removeExpired()).isEqualTo(2);
        assertThat(cleanup.removeExpired()).isZero();
        assertThat(List.of(releaseAsset, previewAsset, draftAsset, fixtureDraftAsset, fixtureRevisionAsset, youngOrphan))
                .allMatch(this::exists);
        assertThat(List.of(firstOrphan, secondOrphan, thirdOrphan, failed)).noneMatch(this::exists);
        for (UUID removed : List.of(firstOrphan, secondOrphan, thirdOrphan)) {
            assertThat(db.queryForObject("SELECT count(*) FROM lesson_asset_chunks WHERE asset_id=?", Long.class, removed))
                    .isZero();
        }
    }

    /** Job пропускает файл с незавершённым закреплением, затем видит сохранённую ссылку. */
    @Test
    void skipsAssetBeingLinkedInConcurrentDraftTransaction() throws Exception {
        var setup = setup();
        UUID asset = uploadText(setup.author());
        age(asset);
        UUID documentId = UUID.randomUUID();
        var linked = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        try (var editor = Executors.newSingleThreadExecutor()) {
            var writer = editor.submit(() -> tx.executeWithoutResult(ignored -> {
                db.update("""
                        INSERT INTO lesson_documents(id,course_id,lesson_id,document)
                        VALUES (?,?,?,CAST(? AS jsonb))
                        """, documentId, setup.courseId(), setup.lessonId(), content(setup.lessonId(), asset).toString());
                db.update("UPDATE lesson_program_entries SET document_id=? WHERE id=?", documentId, setup.lessonId());
                linked.countDown();
                await(finish);
            }));
            try {
                await(linked);
                assertThat(cleanup.removeExpired()).isZero();
            } finally {
                finish.countDown();
            }
            writer.get(10, TimeUnit.SECONDS);
        }
        assertThat(cleanup.removeExpired()).isZero();
        assertThat(exists(asset)).isTrue();
        assertThat(db.queryForObject("SELECT count(*) FROM lesson_draft_assets WHERE asset_id=?", Long.class, asset))
                .isEqualTo(1L);
    }

    private record Setup(Session author, UUID courseId, UUID lessonId, int version) {
        String coursePath() { return ADMIN + "/" + courseId; }
    }

    private Setup setup() throws Exception {
        var user = account();
        setRole(user, Roles.METHODIST);
        var author = login(user.email());
        var course = createCourse(author);
        UUID courseId = UUID.fromString(text(course, "id"));
        String path = ADMIN + "/" + courseId;
        var module = createModule(author, path, version(course), "Раздел", 0);
        var lesson = createLesson(author, path, module.version(), module.id(), true, 0);
        return new Setup(author, courseId, UUID.fromString(lesson.id()), lesson.version());
    }

    private UUID uploadText(Session author) throws Exception {
        return UUID.fromString(text(upload(author, "notes.txt", "text/plain",
                "Материал".getBytes(StandardCharsets.UTF_8)), "id"));
    }

    private JsonNode save(Setup setup, int version, UUID asset) throws Exception {
        return put(setup.author(), setup.coursePath() + "/lessons/" + setup.lessonId() + "/document",
                Map.of("expectedVersion", version, "document", content(setup.lessonId(), asset)));
    }

    private JsonNode content(UUID lessonId, UUID asset) {
        var document = json.createObjectNode().put("schemaVersion", 1).put("lessonId", lessonId.toString());
        var blocks = document.putArray("blocks");
        blocks.addObject().put("id", UUID.randomUUID().toString()).put("type", "text").put("section", "lecture")
                .putObject("content").put("format", "markdown").put("source", "Содержание");
        blocks.addObject().put("id", UUID.randomUUID().toString()).put("type", "material").put("section", "materials")
                .putObject("content").put("assetId", asset.toString()).put("title", "Материал");
        return document;
    }

    private void age(UUID id) {
        db.update("UPDATE lesson_assets SET created_at=now() - interval '2 days' WHERE id=?", id);
    }

    private void pinFixtureAssets(UUID draftAsset, UUID revisionAsset) {
        UUID fixture = UUID.randomUUID();
        UUID revision = UUID.randomUUID();
        db.update("INSERT INTO lesson_fixtures(id,kind,title,data) VALUES (?,'rest','Фикстура','{}')", fixture);
        db.update("""
                INSERT INTO lesson_fixture_revisions(id,fixture_id,kind,title,draft_version,data)
                VALUES (?,?,'rest','Фикстура',0,'{}')
                """, revision, fixture);
        db.update("INSERT INTO lesson_fixture_draft_assets(fixture_id,asset_id) VALUES (?,?)", fixture, draftAsset);
        db.update("INSERT INTO lesson_fixture_revision_assets(revision_id,asset_id) VALUES (?,?)", revision, revisionAsset);
    }

    private boolean exists(UUID id) {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS (SELECT 1 FROM lesson_assets WHERE id=?)", Boolean.class, id));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
