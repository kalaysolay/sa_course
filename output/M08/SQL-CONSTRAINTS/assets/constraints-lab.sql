-- Учебный стенд к лекции 73. Диалект: PostgreSQL 18.
-- Запускайте в отдельном учебном соединении целиком для успешной демонстрации.
-- TEMP-таблицы недоступны другим соединениям; постоянные данные не меняются.
-- В конце ROLLBACK удаляет созданные таблицы и данные.
-- Для ручной проверки ошибочных запросов выполните подготовку БЕЗ BEGIN и ROLLBACK
-- в новом соединении с автоматическим подтверждением каждого запроса.
-- Затем запускайте по одному запросу из комментариев в конце файла.
-- Не повторяйте CREATE TEMP TABLE в соединении, где эти таблицы уже созданы.

BEGIN;

CREATE TEMP TABLE employees (
    employee_id integer,
    full_name text NOT NULL,
    email text NOT NULL,
    CONSTRAINT pk_employees PRIMARY KEY (employee_id),
    CONSTRAINT uq_employees_email UNIQUE (email)
);

CREATE TEMP TABLE gift_declarations (
    declaration_id integer,
    registration_no text NOT NULL,
    employee_id integer NOT NULL,
    reviewer_id integer,
    description text NOT NULL,
    amount numeric(12, 2) NOT NULL,
    status text NOT NULL DEFAULT 'registered',
    external_ref text,
    CONSTRAINT pk_gift_declarations PRIMARY KEY (declaration_id),
    CONSTRAINT uq_gifts_registration_no UNIQUE (registration_no),
    CONSTRAINT uq_gifts_external_ref UNIQUE (external_ref),
    CONSTRAINT fk_gifts_employee FOREIGN KEY (employee_id)
        REFERENCES employees (employee_id),
    CONSTRAINT fk_gifts_reviewer FOREIGN KEY (reviewer_id)
        REFERENCES employees (employee_id),
    CONSTRAINT ck_gifts_amount CHECK (amount >= 0),
    CONSTRAINT ck_gifts_status
        CHECK (status IN ('registered', 'reviewing', 'closed'))
);

INSERT INTO employees (employee_id, full_name, email)
VALUES (10, 'Алия Садыкова', 'aliya@example.org');

INSERT INTO gift_declarations
    (declaration_id, registration_no, employee_id, description, amount)
VALUES
    (101, 'G-2026-001', 10, 'Подарочный блокнот', 5000.00);

INSERT INTO gift_declarations
    (declaration_id, registration_no, employee_id, description, amount)
VALUES
    (102, 'G-2026-002', 10, 'Сувенир без денежной оценки', 0);

-- Ожидаются две строки: status = registered; reviewer_id и external_ref = NULL.
SELECT declaration_id, registration_no, amount, status, reviewer_id, external_ref
FROM gift_declarations
ORDER BY declaration_id;

UPDATE gift_declarations
SET status = DEFAULT
WHERE declaration_id = 101;

-- Удаляет только изменения этой транзакции, включая учебные TEMP-таблицы.
ROLLBACK;

-- Запросы ниже намеренно ошибочны. Запускайте ПО ОДНОМУ после отдельной
-- подготовки без BEGIN/ROLLBACK; в режиме autocommit ошибка не мешает следующему запросу.
-- 1. Повтор регистрационного номера: нарушение uq_gifts_registration_no.
-- INSERT INTO gift_declarations
--     (declaration_id, registration_no, employee_id, description, amount)
-- VALUES (103, 'G-2026-001', 10, 'Календарь', 1000);

-- 2. Отсутствующий сотрудник: нарушение fk_gifts_employee.
-- INSERT INTO gift_declarations
--     (declaration_id, registration_no, employee_id, description, amount)
-- VALUES (103, 'G-2026-003', 999, 'Календарь', 1000);

-- 3. Отрицательная сумма: нарушение ck_gifts_amount; прежняя сумма сохраняется.
-- UPDATE gift_declarations SET amount = -0.01 WHERE declaration_id = 101;

-- 4. Явный NULL не заменяется DEFAULT: нарушение NOT NULL столбца status.
-- UPDATE gift_declarations SET status = NULL WHERE declaration_id = 101;

-- 5. Недопустимый статус: нарушение ck_gifts_status.
-- UPDATE gift_declarations SET status = 'lost' WHERE declaration_id = 101;
