package ru.analystgym.labs;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Ограничивает время хранения тел завершённых lab-операций и оставляет их журнал. */
@Service
public class LabHistoryRetention {
    private final JdbcClient db;
    private final int hours;
    private final int batch;

    public LabHistoryRetention(JdbcClient db,
                               @Value("${labs.retention.raw-operation-hours:24}") int hours,
                               @Value("${labs.retention.operation-cleanup-batch:250}") int batch) {
        if (hours < 1 || batch < 1) throw new IllegalArgumentException("Пределы очистки операций должны быть положительными");
        this.db = db;
        this.hours = hours;
        this.batch = batch;
    }

    /** Убирает старые payload/result только после абсолютного срока среды. */
    @Scheduled(fixedDelayString = "${labs.retention.operation-cleanup-ms:60000}",
            initialDelayString = "${labs.retention.operation-cleanup-initial-ms:60000}")
    @Transactional
    public void purge() {
        db.sql("""
                WITH expired AS (
                    SELECT j.id FROM lab_jobs j JOIN lab_sessions s ON s.id=j.session_id
                    WHERE j.created_at<=now()-(? * interval '1 hour') AND s.absolute_until<=now()
                        AND j.status NOT IN ('queued','running') AND (j.payload IS NOT NULL OR j.result IS NOT NULL)
                    ORDER BY j.created_at,j.id LIMIT ? FOR UPDATE OF j SKIP LOCKED
                )
                UPDATE lab_jobs j SET payload=NULL,result=NULL FROM expired WHERE j.id=expired.id
                """).params(hours, batch).update();
        db.sql("""
                WITH expired AS (
                    SELECT id FROM lab_sessions WHERE absolute_until<=now()-(? * interval '1 hour')
                        AND status IN ('closed','expired','failed') AND provision_payload IS NOT NULL
                    ORDER BY absolute_until,id LIMIT ? FOR UPDATE SKIP LOCKED
                )
                UPDATE lab_sessions s SET provision_payload=NULL FROM expired WHERE s.id=expired.id
                """).params(hours, batch).update();
    }
}
