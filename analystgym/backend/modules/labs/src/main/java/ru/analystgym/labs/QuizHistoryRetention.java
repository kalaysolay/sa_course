package ru.analystgym.labs;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Убирает подробности старых проверок, сохраняя их идентификаторы и проекцию прогресса. */
@Service
public class QuizHistoryRetention {
    private final JdbcClient db;
    private final int detailsDays;
    private final int batchSize;

    public QuizHistoryRetention(JdbcClient db,
                                @Value("${labs.retention.check-details-days:180}") int detailsDays,
                                @Value("${labs.retention.check-cleanup-batch:250}") int batchSize) {
        if (detailsDays < 1 || batchSize < 1) throw new IllegalArgumentException("Пределы хранения проверок должны быть положительными");
        this.db = db;
        this.detailsDays = detailsDays;
        this.batchSize = batchSize;
    }

    /** Возвращает срок, в течение которого владелец может прочитать пояснения. */
    public Instant until(Instant submittedAt) {
        return submittedAt.plus(detailsDays, ChronoUnit.DAYS);
    }

    /** Удаляет только тела ответов ограниченным пакетом. */
    @Scheduled(fixedDelayString = "${labs.retention.check-cleanup-ms:60000}",
            initialDelayString = "${labs.retention.check-cleanup-initial-ms:60000}")
    @Transactional
    public void purge() {
        db.sql("""
                WITH expired AS (
                    SELECT id FROM learning_activity_checks
                    WHERE created_at <= ? AND (result IS NOT NULL OR submitted IS NOT NULL)
                    ORDER BY created_at,id LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE learning_activity_checks c SET result=NULL,submitted=NULL
                FROM expired WHERE c.id=expired.id
                """).params(java.sql.Timestamp.from(Instant.now().minus(detailsDays, ChronoUnit.DAYS)), batchSize).update();
    }
}
