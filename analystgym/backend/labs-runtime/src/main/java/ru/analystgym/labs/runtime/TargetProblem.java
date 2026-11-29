package ru.analystgym.labs.runtime;

import java.util.List;

/** Ошибки учебного API и отдельно отмеченные отказы служебной границы. */
final class TargetProblem extends RuntimeException {
    final int status;
    final String code;
    final List<Field> fields;
    final String authenticate;
    final boolean internal;

    record Field(String path, String message) { }

    TargetProblem(int status, String code, String message) {
        this(status, code, message, List.of(), null, false);
    }

    TargetProblem(int status, String code, String message, List<Field> fields, String authenticate, boolean internal) {
        super(message);
        this.status = status;
        this.code = code;
        this.fields = fields;
        this.authenticate = authenticate;
        this.internal = internal;
    }

    static TargetProblem invalid(String path, String message) {
        return new TargetProblem(422, "invalid_fields", "Проверьте поля заявки", List.of(new Field(path, message)), null, false);
    }

    static TargetProblem missing() {
        return new TargetProblem(404, "not_found", "Ресурс не найден");
    }

    static TargetProblem unauthorized(String challenge) {
        return new TargetProblem(401, "credentials_invalid", "Предъявите учебные учётные данные", List.of(), challenge, false);
    }

    static TargetProblem context(int status, String code) {
        return new TargetProblem(status, code, "Учебный вызов остановлен на служебной границе", List.of(), null, true);
    }
}
