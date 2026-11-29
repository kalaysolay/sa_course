-- Квитанция повтора хранит идентификатор и хеш команды. Обратная связь живёт только в проверке.
UPDATE lesson_command_receipts
SET response=jsonb_build_object('id', response->'id')
WHERE scope LIKE 'quiz:%' AND response ? 'id';

CREATE INDEX learning_quiz_details_expiry ON learning_activity_checks(created_at,id)
    WHERE result IS NOT NULL OR submitted IS NOT NULL;
