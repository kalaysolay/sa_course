package ru.analystgym.content;

import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Уроки используют единый ответ об ошибке с путями полей. */
@RestControllerAdvice
public class LessonErrorHandler {
    /** Оболочка ответа для клиентского API. */
    public record ProblemResponse(Error error) { }
    /** Безопасные поля ответа, доступные в браузере. */
    public record Error(String code, String message, List<LessonProblem.Field> fieldErrors,
                        boolean retryable, UUID traceId) { }

    /** Контролируемая ошибка редактора или прохождения. */
    @ExceptionHandler(LessonProblem.class)
    public ResponseEntity<ProblemResponse> lessonProblem(LessonProblem issue) {
        return ResponseEntity.status(issue.status()).body(new ProblemResponse(
                new Error(issue.code(), issue.getMessage(), issue.fields(), false, UUID.randomUUID())));
    }
}
