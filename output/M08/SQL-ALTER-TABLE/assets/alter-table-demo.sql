-- Урок 74. ALTER TABLE. Учебный happy path для PostgreSQL.
-- Внутренний Compliance: проверки деклараций сотрудников, все имена вымышлены.
-- risk_score — условная учебная шкала, не корпоративная политика.
-- Запускайте весь файл в одном подключении. TEMP TABLE исчезает при его закрытии.
-- Если запускаете повторно, откройте новое подключение: исходные имена должны быть свободны.
-- Таблицы приложения и постоянные данные файл не меняет.

CREATE TEMP TABLE compliance_check (
    check_id integer PRIMARY KEY,
    employee_name varchar(80) NOT NULL,
    source_name varchar(20) NOT NULL,
    risk_score integer NOT NULL,
    CONSTRAINT compliance_check_risk_nonnegative
        CHECK (risk_score >= 0)
);

INSERT INTO compliance_check
    (check_id, employee_name, source_name, risk_score)
VALUES
    (101, 'Алия Нурова', 'Декларация', 20),
    (102, 'Тимур Соколов', 'Уточнение', 75);

ALTER TABLE compliance_check ADD COLUMN review_note text;

-- Ожидается: две строки с NULL в review_note.
SELECT check_id, review_note FROM compliance_check ORDER BY check_id;

ALTER TABLE compliance_check
    ALTER COLUMN review_note SET DEFAULT 'Комментарий пока не внесён';

INSERT INTO compliance_check
    (check_id, employee_name, source_name, risk_score)
VALUES (103, 'Дана Иманова', 'Уточнение', 30);

INSERT INTO compliance_check
    (check_id, employee_name, source_name, risk_score, review_note)
VALUES (104, 'Илья Орлов', 'Декларация', 50, NULL);

-- Ожидается: 101, 102, 104 = NULL; 103 = 'Комментарий пока не внесён'.
SELECT check_id, review_note FROM compliance_check ORDER BY check_id;

ALTER TABLE compliance_check ALTER COLUMN review_note DROP DEFAULT;

-- Ожидаемая ошибка на этом этапе (не выполняется): старые строки содержат NULL.
-- ALTER TABLE compliance_check ALTER COLUMN review_note SET NOT NULL;

-- Эти значения считаются подтверждёнными только в рамках учебного сценария.
UPDATE compliance_check
SET review_note = CASE check_id
    WHEN 101 THEN 'Декларация проверена, уточнения не требуются'
    WHEN 102 THEN 'Сведения о подарке переданы на уточнение'
    WHEN 103 THEN 'Уточнение сотрудника сверено с декларацией'
    WHEN 104 THEN 'Сведения декларации проверены повторно'
END
WHERE check_id IN (101, 102, 103, 104);

-- Ожидается: 0.
SELECT COUNT(*) AS missing_notes FROM compliance_check WHERE review_note IS NULL;

ALTER TABLE compliance_check ALTER COLUMN review_note SET NOT NULL;

-- Ожидаемая ошибка (не выполняется): теперь NULL запрещён.
-- UPDATE compliance_check SET review_note = NULL WHERE check_id = 101;

ALTER TABLE compliance_check ALTER COLUMN review_note DROP NOT NULL;
ALTER TABLE compliance_check ALTER COLUMN review_note SET NOT NULL;

ALTER TABLE compliance_check RENAME COLUMN review_note TO reviewer_note;
ALTER TABLE compliance_check ALTER COLUMN source_name TYPE varchar(120);

-- Ожидается: четыре прежних комментария под новым именем столбца.
SELECT check_id, source_name, reviewer_note FROM compliance_check ORDER BY check_id;

-- Ожидается: пустой результат; все исходные оценки входят в диапазон.
SELECT check_id, risk_score FROM compliance_check
WHERE risk_score < 0 OR risk_score > 100;

ALTER TABLE compliance_check
    ADD CONSTRAINT compliance_check_risk_range
    CHECK (risk_score BETWEEN 0 AND 100);
ALTER TABLE compliance_check DROP CONSTRAINT compliance_check_risk_nonnegative;

-- Ожидаемая ошибка (не выполняется): нарушает новое ограничение диапазона.
-- UPDATE compliance_check SET risk_score = 150 WHERE check_id = 101;

ALTER TABLE compliance_check ADD COLUMN import_hint text;
UPDATE compliance_check SET import_hint = 'Сверено с исходной декларацией' WHERE check_id = 103;
ALTER TABLE compliance_check DROP COLUMN import_hint;

ALTER TABLE compliance_check RENAME TO declaration_check;

-- Итог: четыре строки; риски 20, 75, 30, 50; заполненный reviewer_note.
SELECT check_id, employee_name, source_name, risk_score, reviewer_note
FROM declaration_check ORDER BY check_id;

-- Проверка структуры: source_name = varchar(120), reviewer_note обязателен,
-- значения по умолчанию для reviewer_note нет, import_hint отсутствует.
SELECT column_name, data_type, character_maximum_length, is_nullable, column_default
FROM information_schema.columns
WHERE table_schema LIKE 'pg_temp_%' AND table_name = 'declaration_check'
ORDER BY ordinal_position;
