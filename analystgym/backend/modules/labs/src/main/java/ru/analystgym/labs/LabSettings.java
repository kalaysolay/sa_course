package ru.analystgym.labs;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.http.HttpStatus;
import ru.analystgym.content.LessonProblem;

/** Серверные ограничения лабораторий. Они никогда не выводятся из JSON автора. */
@ConfigurationProperties("labs")
public record LabSettings(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("false") boolean restEnabled,
        @DefaultValue("false") boolean sqlEnabled,
        @DefaultValue Sessions sessions,
        @DefaultValue Admission admission,
        @DefaultValue Protection protection,
        @DefaultValue Rest rest,
        @DefaultValue Sql sql) {

    public LabSettings {
        if (sessions.idleTtlSeconds() < 1 || sessions.absoluteTtlSeconds() < sessions.idleTtlSeconds()
                || sessions.perUserLive() < 1 || sessions.yieldAfterSeconds() < 1 || sessions.provisionTimeoutMs() < 1
                || admission.maxQueued() < 1 || admission.queueTimeoutMs() < 1
                || admission.runningOperations() < 1 || admission.runningLearningOperations() < 1
                || admission.runningCheckOperations() < 1 || admission.perUserOperationsPerMinute() < 1
                || admission.perUserStartsPerMinute() < 1 || admission.perUserChecksPerMinute() < 1
                || admission.perUserResetsPerMinute() < 1 || admission.restLearningWorkspaces() < 1
                || admission.sqlLearningWorkspaces() < 1 || admission.restCheckWorkspaces() < 1
                || admission.sqlCheckWorkspaces() < 1 || admission.sqlRunningLearningOperations() < 1
                || admission.sqlRunningCheckOperations() < 1 || protection.watchdogHeartbeatMs() < 1
                || protection.ownerOperationRecordsPerDay() < 1 || protection.globalOperationRecordsPerDay() < 1
                || protection.ownerExecutionSecondsPerHour() < 1 || protection.globalExecutionSecondsPerHour() < 1
                || protection.maxJobPayloadBytes() < 1 || protection.maxJobResultBytes() < 1
                || rest.executionTimeoutMs() < 1 || sql.executionTimeoutMs() < 1) {
            throw new IllegalArgumentException("Несогласованные ограничения лабораторий");
        }
    }

    /** Обычные команды включаются отдельно для каждого типа практики. */
    public void requireEnabled(Kind kind) {
        if (!enabled || (kind == Kind.REST && !restEnabled) || (kind == Kind.SQL && !sqlEnabled)) {
            throw new LessonProblem(HttpStatus.SERVICE_UNAVAILABLE, "capability_unavailable",
                    "Этот вид лаборатории временно недоступен", List.of());
        }
    }

    /** Время работы команды задаёт политика контроллера. */
    public int executionMs(Kind kind) {
        return kind == Kind.SQL ? sql.executionTimeoutMs() : rest.executionTimeoutMs();
    }

    /** Вид среды, определяемый закреплённым заданием. */
    public enum Kind {
        REST, SQL;
        public String key() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    /**
     * Ограничения времени жизни среды. Если свободных мест нет, REST-среда без действий дольше
     * yieldAfterSeconds уступает место новому ученику, не дожидаясь idleTtlSeconds.
     */
    public record Sessions(@DefaultValue("600") int idleTtlSeconds, @DefaultValue("1800") int absoluteTtlSeconds,
                           @DefaultValue("2") int perUserLive, @DefaultValue("30000") int provisionTimeoutMs,
                           @DefaultValue("120") int yieldAfterSeconds) { }
    /**
     * Общие, личные и выделенные слоты. После каждого запроса решение проверяется само, поэтому
     * проверок в минуту не меньше, чем операций: иначе ученик упирается в лимит, исправляя ошибки.
     */
    public record Admission(@DefaultValue("20") int maxQueued, @DefaultValue("15000") int queueTimeoutMs,
                            @DefaultValue("2") int runningOperations, @DefaultValue("1") int runningLearningOperations,
                            @DefaultValue("1") int runningCheckOperations, @DefaultValue("20") int perUserOperationsPerMinute,
                            @DefaultValue("3") int perUserStartsPerMinute, @DefaultValue("30") int perUserChecksPerMinute,
                            @DefaultValue("2") int perUserResetsPerMinute, @DefaultValue("8") int restLearningWorkspaces,
                            @DefaultValue("8") int sqlLearningWorkspaces, @DefaultValue("1") int restCheckWorkspaces,
                            @DefaultValue("1") int sqlCheckWorkspaces, @DefaultValue("1") int sqlRunningLearningOperations,
                            @DefaultValue("1") int sqlRunningCheckOperations) { }
    /** Пределы надзора и накопительных записей. */
    public record Protection(@DefaultValue("500") int watchdogHeartbeatMs,
                             @DefaultValue("1000") int ownerOperationRecordsPerDay,
                             @DefaultValue("20000") int globalOperationRecordsPerDay,
                             @DefaultValue("120") int ownerExecutionSecondsPerHour,
                             @DefaultValue("3600") int globalExecutionSecondsPerHour,
                             @DefaultValue("1310720") int maxJobPayloadBytes,
                             @DefaultValue("1310720") int maxJobResultBytes) { }
    /** Жёсткий бюджет REST-команды. */
    public record Rest(@DefaultValue("10000") int executionTimeoutMs) { }
    /** Жёсткий бюджет SQL-команды. */
    public record Sql(@DefaultValue("5000") int executionTimeoutMs) { }
}
