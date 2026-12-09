-- Урок 69. INSERT. Самостоятельная учебная модель Compliance.
-- PostgreSQL; выполнять в отдельной учебной БД, в одном соединении.
-- Это учебные примеры, а не каноническая схема проекта.
-- Полный файл выполняет удачный сценарий и отменяет его изменения.
-- Для повторного выполнения полного файла откройте новое соединение:
-- временные таблицы предыдущего соединения создаются только один раз.

-- Подготовка. Для ручного прохождения лекции выполните этот раздел,
-- включая завершающий COMMIT, затем выполняйте запросы из лекции.
BEGIN;

CREATE TEMP TABLE insert_employees (
    employee_id integer PRIMARY KEY,
    full_name text NOT NULL
);

CREATE TEMP TABLE insert_requests (
    request_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    request_code text NOT NULL UNIQUE,
    employee_id integer NOT NULL REFERENCES insert_employees (employee_id),
    counterparty text NOT NULL,
    status text NOT NULL DEFAULT 'new'
        CHECK (status IN ('new', 'in_review')),
    comment text
);

CREATE TEMP TABLE insert_review_tasks (
    task_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    request_id bigint NOT NULL UNIQUE REFERENCES insert_requests (request_id),
    task_status text NOT NULL DEFAULT 'queued'
        CHECK (task_status IN ('queued', 'done'))
);

INSERT INTO insert_employees (employee_id, full_name)
VALUES (101, 'Алия Садыкова'), (102, 'Дмитрий Орлов');
COMMIT;
-- Конец подготовки. Сотрудников 2; заявок и заданий 0.

-- Основной сценарий. Его изменения отменяются в конце.
BEGIN;

INSERT INTO insert_requests (request_code, employee_id, counterparty)
VALUES ('REQ-69-001', 101, 'Альфа')
RETURNING request_id, request_code, status, comment;

SELECT request_code, employee_id, counterparty, status
FROM insert_requests
WHERE request_code = 'REQ-69-001';

INSERT INTO insert_requests
    (request_code, employee_id, counterparty, status, comment)
VALUES
    ('REQ-69-002', 102, 'Бета', DEFAULT, NULL),
    ('REQ-69-003', 101, 'Гамма', 'in_review', 'Передана офицеру')
RETURNING request_code, status, comment;

-- Предварительная проверка: 2 строки, REQ-69-001 и REQ-69-002.
SELECT request_id, request_code
FROM insert_requests
WHERE status = 'new'
ORDER BY request_code;

INSERT INTO insert_review_tasks (request_id)
SELECT request_id
FROM insert_requests
WHERE status = 'new'
RETURNING task_id, request_id, task_status;

SELECT r.request_code, t.task_status
FROM insert_review_tasks AS t
JOIN insert_requests AS r ON r.request_id = t.request_id
ORDER BY r.request_code;
-- Ожидается: REQ-69-001 | queued; REQ-69-002 | queued.

SELECT COUNT(*) AS request_count FROM insert_requests; -- 3
SELECT COUNT(*) AS task_count FROM insert_review_tasks; -- 2

ROLLBACK;

SELECT COUNT(*) AS requests_after_rollback FROM insert_requests; -- 0
SELECT COUNT(*) AS tasks_after_rollback FROM insert_review_tasks; -- 0
SELECT COUNT(*) AS employees_after_rollback FROM insert_employees; -- 2

-- Ошибочные примеры из лекции выполняйте отдельно, каждый между
-- собственными BEGIN и ROLLBACK. В полном сценарии ошибок нет.
