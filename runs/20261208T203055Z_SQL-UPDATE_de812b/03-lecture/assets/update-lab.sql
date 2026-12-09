-- Учебный стенд урока 70. Диалект: PostgreSQL.
-- Внутренний Compliance: проверки деклараций сотрудников; имена и данные условные.
-- Выполняйте весь файл в отдельном учебном подключении.
-- Таблица временная: видна только в текущем подключении и исчезает при его закрытии.
-- Повторный запуск файла в том же подключении сбрасывает только эту временную таблицу.
-- Перед сбросом завершите открытый учебный блок командой ROLLBACK.

DROP TABLE IF EXISTS pg_temp.compliance_checks;

CREATE TEMP TABLE compliance_checks (
    check_id integer PRIMARY KEY,
    employee_name text NOT NULL,
    status text NOT NULL CHECK (status IN ('new', 'in_review', 'closed')),
    assigned_to text,
    attempts integer NOT NULL CHECK (attempts >= 0),
    review_note text
);

INSERT INTO compliance_checks
    (check_id, employee_name, status, assigned_to, attempts, review_note)
VALUES
    (101, 'Нурлан Садыков', 'new', NULL, 0, NULL),
    (102, 'Мария Ким', 'new', NULL, 1, 'Не хватает документа'),
    (103, 'Илья Орлов', 'in_review', 'Алия', 2, NULL),
    (104, 'Нурлан Садыков', 'closed', 'Дана', 1, 'Проверка завершена'),
    (105, 'Елена Волкова', 'new', 'Дана', 0, NULL);

SELECT check_id, employee_name, status, assigned_to, attempts, review_note
FROM compliance_checks
ORDER BY check_id;
