package ru.analystgym.courses;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.analystgym.kernel.LearningCompletion;

/** Восстанавливает прогресс из подтверждённых проверок после перезапуска процесса. */
@Service
public class LearningProgressProjector {
    private final JdbcClient db;
    private final int batchSize;

    public LearningProgressProjector(JdbcClient db, @Value("${content.lessons.completion-batch-size:50}") int batchSize) {
        if (batchSize < 1) throw new IllegalArgumentException("Группа проекции должна быть непустой");
        this.db = db;
        this.batchSize = batchSize;
    }

    /** Записывает inbox, progress и подтверждение доставки в одной транзакции. */
    @Scheduled(fixedDelayString = "${content.lessons.completion-poll-ms:500}",
            initialDelayString = "${content.lessons.completion-initial-delay-ms:500}")
    @Transactional
    public void drain() {
        var events = db.sql("""
                SELECT sequence,check_id,run_id,placement_id,outcome,occurred_at FROM learning_completion_outbox
                WHERE delivered_at IS NULL ORDER BY sequence LIMIT ? FOR UPDATE SKIP LOCKED
                """).param(batchSize).query((row, i) -> new LearningCompletion(row.getLong(1), row.getObject(2, java.util.UUID.class),
                        row.getObject(3, java.util.UUID.class), row.getObject(4, java.util.UUID.class), row.getString(5),
                        row.getTimestamp(6).toInstant())).list();
        for (var event : events) {
            if (db.sql("INSERT INTO learning_completion_inbox(check_id) VALUES (?) ON CONFLICT DO NOTHING")
                    .param(event.checkId()).update() == 1) project(event);
            db.sql("UPDATE learning_completion_outbox SET delivered_at=now() WHERE check_id=?")
                    .param(event.checkId()).update();
        }
    }

    private void project(LearningCompletion event) {
        db.sql("""
                INSERT INTO learning_placement_progress
                    (run_id,placement_id,first_passed_at,last_event_sequence,last_check_id,last_outcome)
                VALUES (?,?,CASE WHEN ?='passed' THEN CAST(? AS timestamptz) ELSE NULL END,?,?,?)
                ON CONFLICT (run_id,placement_id) DO UPDATE SET
                    first_passed_at=LEAST(learning_placement_progress.first_passed_at,excluded.first_passed_at),
                    last_event_sequence=GREATEST(learning_placement_progress.last_event_sequence,excluded.last_event_sequence),
                    last_check_id=CASE WHEN learning_placement_progress.last_event_sequence < excluded.last_event_sequence
                        THEN excluded.last_check_id ELSE learning_placement_progress.last_check_id END,
                    last_outcome=CASE WHEN learning_placement_progress.last_event_sequence < excluded.last_event_sequence
                        THEN excluded.last_outcome ELSE learning_placement_progress.last_outcome END
                """).params(event.runId(), event.placementId(), event.outcome(), java.sql.Timestamp.from(event.occurredAt()),
                        event.sequence(), event.checkId(), event.outcome()).update();
    }
}
