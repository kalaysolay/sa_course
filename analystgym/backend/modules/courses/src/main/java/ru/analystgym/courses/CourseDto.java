package ru.analystgym.courses;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ru.analystgym.content.LessonDocument;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.PublicLessonDocument;

/** Отдельные представления программы для редактора и ученика. */
public final class CourseDto {
    private CourseDto() { }

    /** Метаданные урока без документа. */
    public record Lesson(UUID id, String title, String objective, int durationMinutes, boolean preview) { }
    /** Упорядоченная часть программы курса. */
    public record Module(UUID id, String title, List<Lesson> lessons) { }
    /** Редакционная версия всего агрегата. */
    public record Draft(UUID id, String slug, long version, String title, String description, String audience,
                        List<String> outcomes, List<Module> modules, UUID currentReleaseId, boolean archived) { }
    /** Метаданные, доступные в каталоге и на странице курса. */
    public record Overview(UUID id, String slug, UUID releaseId, String title, String description, String audience,
                           List<String> outcomes, List<Module> modules) { }
    /** Снимок программы и документов, который не меняется после публикации. */
    public record Manifest(Overview overview, List<PinnedLesson> lessons) { }
    /** Точная редакция документа, привязанная к уроку. */
    public record PinnedLesson(UUID revisionId, Lesson lesson, LessonDocument document) { }
    /** Результат загрузки самого урока. */
    public record LessonView(String title, PublicLessonDocument document) { }
    /** Результат публикационной проверки конкретного снимка. */
    public record Preflight(UUID id, String status, String statusUrl, long version, String snapshotHash,
                            List<LessonProblem.Field> fieldErrors) { }
    /** Опубликованная версия и её состояние доступности. */
    public record Release(UUID id, long number, Manifest manifest, Instant publishedAt, boolean available,
                          String withdrawalReason) { }
    /** Порядок модуля и всех входящих в него уроков. */
    public record ModuleOrder(UUID id, List<UUID> lessonIds) { }
}
