package ru.analystgym.content;

import java.util.List;
import org.springframework.http.HttpStatus;

/** Адресуемая ошибка контракта редактора и портала. */
public final class LessonProblem extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final List<Field> fields;

    public LessonProblem(HttpStatus status, String code, String message, List<Field> fields) {
        super(message);
        this.status = status;
        this.code = code;
        this.fields = List.copyOf(fields);
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
    public List<Field> fields() { return fields; }

    /** Поле документа или команды, которое можно подсветить в редакторе. */
    public record Field(String path, String message) {
    }

    /** Некорректное поле запроса. */
    public static LessonProblem invalid(String path, String message) {
        return new LessonProblem(HttpStatus.BAD_REQUEST, "invalid_payload", message, List.of(new Field(path, message)));
    }

    /** Данные отсутствуют или недоступны в данном контексте. */
    public static LessonProblem missing() {
        return new LessonProblem(HttpStatus.NOT_FOUND, "not_found", "Объект недоступен", List.of());
    }

    /** Состояние изменилось или ключ команды уже привязан к другим данным. */
    public static LessonProblem conflict(String code, String message) {
        return new LessonProblem(HttpStatus.CONFLICT, code, message, List.of());
    }
}
