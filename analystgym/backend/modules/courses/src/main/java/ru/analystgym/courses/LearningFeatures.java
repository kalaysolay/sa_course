package ru.analystgym.courses;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import ru.analystgym.content.LessonProblem;

/** Общий переключатель новых прохождений и проверок. */
@Component
public class LearningFeatures {
    private final boolean enabled;

    public LearningFeatures(@Value("${features.interactive-lessons-enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    /** Прекращает новые команды, сохраняя доступ к уже записанному состоянию. */
    public void requireEnabled() {
        if (!enabled) throw new LessonProblem(HttpStatus.SERVICE_UNAVAILABLE, "capability_unavailable",
                "Новые прохождения и проверки временно недоступны", List.of());
    }
}
