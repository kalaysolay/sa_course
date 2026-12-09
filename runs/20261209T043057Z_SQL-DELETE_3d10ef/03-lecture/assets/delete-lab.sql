-- Урок 71. Подготовка учебного набора PostgreSQL.
-- Откройте отдельное подключение к учебной базе. Выполните этот файл один раз,
-- затем примеры лекции в том же подключении. Для нового набора откройте
-- новое подключение: временные таблицы живут только в текущей сессии.
-- Это подготовка данных, а не каноническая схема проекта Compliance.
-- На стадии подготовки не должно быть уже открытой транзакции.

BEGIN;

CREATE TEMP TABLE compliance_checks (
    check_id integer PRIMARY KEY,
    status text NOT NULL,
    is_test boolean NOT NULL
);

CREATE TEMP TABLE check_events (
    event_id integer PRIMARY KEY,
    check_id integer NOT NULL REFERENCES compliance_checks (check_id)
        ON DELETE RESTRICT
);

INSERT INTO compliance_checks (check_id, status, is_test) VALUES
    (101, 'DRAFT', true),
    (102, 'DRAFT', true),
    (103, 'DRAFT', false),
    (104, 'IN_PROGRESS', false),
    (105, 'CLOSED', false),
    (106, 'IN_PROGRESS', true);

INSERT INTO check_events (event_id, check_id) VALUES (201, 105);

COMMIT;

SELECT check_id, status, is_test
FROM compliance_checks
ORDER BY check_id;

-- Ожидаются шесть строк: 101, 102, 103, 104, 105, 106.
-- Событие 201 связано с проверкой 105; у проверок 101 и 102 событий нет.
-- Теперь можно выполнить основной транзакционный прогон из лекции.
