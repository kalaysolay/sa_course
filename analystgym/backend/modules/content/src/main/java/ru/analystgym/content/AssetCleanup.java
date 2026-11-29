package ru.analystgym.content;

import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Удаляет просроченные загрузки, которые больше не удерживает учебный контент. */
@Component
public class AssetCleanup {
    private final NamedParameterJdbcTemplate db;
    private final int stagingTtlHours;
    private final int orphanGraceHours;
    private final int batchSize;

    /** Устанавливает время на редактирование и число удалений за один проход. */
    public AssetCleanup(NamedParameterJdbcTemplate db,
                        @Value("${content.assets.staging-ttl-hours:24}") int stagingTtlHours,
                        @Value("${content.assets.orphan-grace-hours:24}") int orphanGraceHours,
                        @Value("${content.assets.cleanup-batch-size:8}") int batchSize) {
        if (stagingTtlHours < 1 || orphanGraceHours < 1 || batchSize < 1 || batchSize > 128) {
            throw new IllegalArgumentException("Несогласованные лимиты очистки content.assets");
        }
        this.db = db;
        this.stagingTtlHours = stagingTtlHours;
        this.orphanGraceHours = orphanGraceHours;
        this.batchSize = batchSize;
    }

    /** Освобождает одну партию. Части файла удаляет внешний ключ с каскадом. */
    @Scheduled(fixedDelayString = "${content.assets.cleanup-delay-ms:3600000}",
            initialDelayString = "${content.assets.cleanup-delay-ms:3600000}")
    @Transactional(isolation = Isolation.READ_COMMITTED, timeoutString = "${content.assets.cleanup-timeout-seconds:30}")
    public int removeExpired() {
        var ids = db.queryForList("""
                SELECT a.id FROM lesson_assets a
                WHERE a.created_at < now() - (CASE WHEN a.state='ready' THEN :orphanGrace ELSE :stagingTtl END
                                              * interval '1 hour')
                  AND NOT EXISTS (SELECT 1 FROM lesson_referenced_assets r WHERE r.asset_id=a.id)
                ORDER BY a.created_at, a.id LIMIT :batchSize FOR UPDATE OF a SKIP LOCKED
                """, Map.of("orphanGrace", orphanGraceHours, "stagingTtl", stagingTtlHours, "batchSize", batchSize),
                UUID.class);
        if (ids.isEmpty()) {
            return 0;
        }
        // Новый снимок видит удержания, зафиксированные между выборкой и блокировкой.
        // Блокировка файла удерживается до удаления, новые FK не пройдут одновременно.
        return db.update("""
                DELETE FROM lesson_assets a WHERE a.id IN (:ids)
                  AND NOT EXISTS (SELECT 1 FROM lesson_referenced_assets r WHERE r.asset_id=a.id)
                """, Map.of("ids", ids));
    }
}
