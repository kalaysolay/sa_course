package ru.analystgym.courses;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.analystgym.content.LessonProblem;
import ru.analystgym.content.LessonDocuments;
import ru.analystgym.identity.repo.UserRepository;

/** Витрина и чтение уроков из опубликованного снимка. */
@RestController
@RequestMapping("/api/courses")
public class CourseCatalogController {
    private final CourseReleases releases;
    private final UserRepository users;
    private final int maxPageSize;
    private final LessonDocuments documents;

    public CourseCatalogController(CourseReleases releases, UserRepository users, LessonDocuments documents,
                                   @Value("${content.lessons.max-page-size:100}") int maxPageSize) {
        this.releases = releases;
        this.users = users;
        this.maxPageSize = maxPageSize;
        this.documents = documents;
    }

    /** Публичная страница каталога. */
    @GetMapping
    public List<CourseDto.Overview> catalog(@RequestParam(defaultValue = "0") int offset,
                                            @RequestParam(defaultValue = "50") int pageSize) {
        if (offset < 0 || pageSize < 1 || pageSize > maxPageSize) {
            throw LessonProblem.invalid("pageSize", "Проверьте параметры страницы");
        }
        return releases.catalog(offset, pageSize);
    }

    /** Опубликованная программа без текста закрытых уроков. */
    @GetMapping("/{course}")
    public CourseDto.Overview overview(@PathVariable String course) {
        return releases.overview(course);
    }

    /** Гостевой урок читается только при явно опубликованном preview. */
    @GetMapping("/{course}/preview-lessons/{lesson}")
    public CourseDto.LessonView preview(@PathVariable String course, @PathVariable UUID lesson) {
        var pinned = releases.lesson(releases.current(course), lesson, true);
        return new CourseDto.LessonView(pinned.lesson().title(), documents.publicView(pinned.document()));
    }

    /** Чтение действующего урока вошедшим пользователем. */
    @GetMapping("/{course}/lessons/{lesson}")
    public ResponseEntity<CourseDto.LessonView> lesson(@AuthenticationPrincipal UUID user, @PathVariable String course,
                                                       @PathVariable UUID lesson) {
        if (user == null || !users.existsById(user)) throw LessonProblem.missing();
        var pinned = releases.lesson(releases.current(course), lesson, false);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new CourseDto.LessonView(pinned.lesson().title(), documents.publicView(pinned.document())));
    }
}
