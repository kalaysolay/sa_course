# SQL-пример HR → Compliance

Пример для пустой учебной базы PostgreSQL. Скрипт создаёт интерфейсы и роли, показывает исходный снимок и записывает три кадровых изменения. Для повторного запуска используйте новую пустую базу. Команда ACK показана в конце.

Исполняемая копия входит в пакет под именем `hr-integration-interfaces.sql`.

```sql
-- PostgreSQL 18. Выполнить в пустой учебной базе от имени владельца HR
-- с правом создания схемы и ролей. Все данные синтетические.
BEGIN;

CREATE SCHEMA hr;
CREATE SCHEMA hr_export;
CREATE ROLE compliance_roster_reader NOLOGIN;
CREATE ROLE compliance_change_worker NOLOGIN;

CREATE TABLE hr.employee (
    employee_id bigint PRIMARY KEY CHECK (employee_id > 0),
    department_id integer,
    status text NOT NULL,
    record_version bigint NOT NULL CHECK (record_version > 0),
    updated_at timestamptz NOT NULL,
    CHECK (
        (status IN ('ACTIVE', 'TERMINATED')
            AND department_id IS NOT NULL AND department_id > 0)
        OR (status = 'REMOVED' AND department_id IS NULL)
    )
);

CREATE VIEW hr_export.employee_roster_v1 AS
SELECT employee_id, department_id, status, record_version, updated_at
FROM hr.employee;

CREATE TABLE hr_export.employee_change_v1 (
    event_id bigint GENERATED ALWAYS AS IDENTITY (START WITH 501)
        PRIMARY KEY CHECK (event_id > 0),
    schema_version smallint NOT NULL DEFAULT 1 CHECK (schema_version > 0),
    operation text NOT NULL,
    employee_id bigint NOT NULL CHECK (employee_id > 0),
    record_version bigint NOT NULL CHECK (record_version > 0),
    department_id integer,
    status text NOT NULL,
    updated_at timestamptz NOT NULL,
    UNIQUE (employee_id, record_version),
    CHECK (
        (operation = 'UPSERT' AND status IN ('ACTIVE', 'TERMINATED')
            AND department_id IS NOT NULL AND department_id > 0)
        OR (operation = 'DELETE' AND status = 'REMOVED' AND department_id IS NULL)
    )
);

CREATE TABLE hr_export.employee_change_ack_v1 (
    consumer_id text NOT NULL CHECK (consumer_id = 'compliance-hr-v1'),
    event_id bigint NOT NULL REFERENCES hr_export.employee_change_v1(event_id),
    acknowledged_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (consumer_id, event_id)
);

REVOKE ALL ON SCHEMA hr, hr_export FROM PUBLIC;
GRANT USAGE ON SCHEMA hr_export
TO compliance_roster_reader, compliance_change_worker;
GRANT SELECT ON hr_export.employee_roster_v1 TO compliance_roster_reader;
GRANT SELECT ON hr_export.employee_change_v1, hr_export.employee_change_ack_v1
TO compliance_change_worker;
GRANT INSERT (consumer_id, event_id) ON hr_export.employee_change_ack_v1
TO compliance_change_worker;

INSERT INTO hr.employee
    (employee_id, department_id, status, record_version, updated_at)
VALUES
    (1042, 18, 'ACTIVE', 7, '2026-11-27 09:00:00+00'),
    (1050, 27, 'ACTIVE', 3, '2026-11-27 09:03:00+00'),
    (1066, 18, 'TERMINATED', 10, '2026-11-27 09:07:00+00');

COMMIT;

-- Режим первого чтения из отдельной сессии под ролью чтения.
-- Для следующих страниц заменить 0 последним ключом принятой страницы.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL ROLE compliance_roster_reader;
SELECT count(*) AS expected_rows FROM hr_export.employee_roster_v1;
SELECT employee_id, department_id, status, record_version, updated_at
FROM hr_export.employee_roster_v1
WHERE employee_id > 0
ORDER BY employee_id
LIMIT 2;
SELECT employee_id, department_id, status, record_version, updated_at
FROM hr_export.employee_roster_v1
WHERE employee_id > 1050
ORDER BY employee_id
LIMIT 2;
COMMIT;

-- HR: для каждого кадрового изменения оба действия выполняются атомарно.
-- RETURNING отдаёт итоговые данные из изменённой строки. Сбой вставки
-- откатывает изменение кадрового факта вместе с операцией.
WITH changed AS (
    UPDATE hr.employee
    SET department_id = 27, record_version = record_version + 1,
        updated_at = '2026-11-27 09:15:00+00'
    WHERE employee_id = 1042 AND record_version = 7
    RETURNING employee_id, record_version, department_id, status, updated_at
)
INSERT INTO hr_export.employee_change_v1
    (operation, employee_id, record_version, department_id, status, updated_at)
SELECT 'UPSERT', employee_id, record_version, department_id, status, updated_at
FROM changed;

WITH changed AS (
    UPDATE hr.employee
    SET status = 'TERMINATED', record_version = record_version + 1,
        updated_at = '2026-11-27 09:16:00+00'
    WHERE employee_id = 1050 AND record_version = 3
    RETURNING employee_id, record_version, department_id, status, updated_at
)
INSERT INTO hr_export.employee_change_v1
    (operation, employee_id, record_version, department_id, status, updated_at)
SELECT 'UPSERT', employee_id, record_version, department_id, status, updated_at
FROM changed;

WITH changed AS (
    UPDATE hr.employee
    SET department_id = NULL, status = 'REMOVED',
        record_version = record_version + 1,
        updated_at = '2026-11-27 09:17:00+00'
    WHERE employee_id = 1066 AND record_version = 10
    RETURNING employee_id, record_version, department_id, status, updated_at
)
INSERT INTO hr_export.employee_change_v1
    (operation, employee_id, record_version, department_id, status, updated_at)
SELECT 'DELETE', employee_id, record_version, department_id, status, updated_at
FROM changed;

-- Обработчик Compliance выбирает неподтверждённые события.
-- В каждом опросе используется отсутствие ACK. Порядок в странице
-- не предполагает, что меньшие идентификаторы уже закоммичены.
SET ROLE compliance_change_worker;
SELECT e.event_id, e.schema_version, e.operation, e.employee_id,
       e.record_version, e.department_id, e.status, e.updated_at
FROM hr_export.employee_change_v1 AS e
WHERE NOT EXISTS (
    SELECT 1
    FROM hr_export.employee_change_ack_v1 AS a
    WHERE a.consumer_id = 'compliance-hr-v1' AND a.event_id = e.event_id
)
ORDER BY e.event_id
LIMIT 500;
RESET ROLE;

-- Следующий запрос выполняется после подтверждённого локального COMMIT
-- в базе Compliance. В учебном файле оставлен комментарием, поскольку
-- выполнение опубликованного файла не создаёт и не меняет базу Compliance.
--
-- SET ROLE compliance_change_worker;
-- INSERT INTO hr_export.employee_change_ack_v1 (consumer_id, event_id)
-- VALUES ('compliance-hr-v1', 501)
-- ON CONFLICT (consumer_id, event_id) DO NOTHING;
-- RESET ROLE;
```
