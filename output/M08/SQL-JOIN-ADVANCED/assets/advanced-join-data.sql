-- Лекция 67. Более сложные JOIN
-- Учебные примеры внутреннего Compliance, не каноническая схема проекта.
-- PostgreSQL: выполните файл один раз в отдельном учебном подключении.
-- Все таблицы временные; они исчезнут при закрытии подключения.
-- Для повторного запуска откройте новое подключение.
-- Запросы используют также совместимый с SQLite синтаксис.
-- Инструмент выполнения SQL может показывать NULL пустой ячейкой.
-- employees: сотрудники; compliance_requests: поданные ими обращения.
-- request_flags: учебные отметки, добавленные при разборе обращений.
-- confirmed/possible/dismissed: подтверждена/требует уточнения/отклонена.

CREATE TEMP TABLE employees (
    employee_id INTEGER PRIMARY KEY,
    employee_name TEXT NOT NULL
);
CREATE TEMP TABLE compliance_requests (
    request_id INTEGER PRIMARY KEY,
    employee_id INTEGER NOT NULL REFERENCES employees (employee_id)
);
CREATE TEMP TABLE request_flags (
    flag_id INTEGER PRIMARY KEY,
    request_id INTEGER NOT NULL REFERENCES compliance_requests (request_id),
    status TEXT NOT NULL
);
INSERT INTO employees (employee_id, employee_name) VALUES
    (1, 'Марина'), (2, 'Данияр'), (3, 'Ольга');
INSERT INTO compliance_requests (request_id, employee_id) VALUES
    (101, 1), (102, 1), (103, 2);
INSERT INTO request_flags (flag_id, request_id, status) VALUES
    (1001, 101, 'confirmed'),
    (1002, 101, 'possible'),
    (1003, 102, 'dismissed');

-- Отдельный набор внутренних комплаенс-офицеров и их руководителей.
CREATE TEMP TABLE analysts (
    analyst_id INTEGER PRIMARY KEY,
    analyst_name TEXT NOT NULL,
    manager_id INTEGER REFERENCES analysts (analyst_id)
);
INSERT INTO analysts (analyst_id, analyst_name, manager_id) VALUES
    (10, 'Ирина', NULL), (20, 'Алия', 10), (30, 'Павел', 10);

CREATE TEMP TABLE request_comments (
    comment_id INTEGER PRIMARY KEY,
    request_id INTEGER NOT NULL REFERENCES compliance_requests (request_id)
);
INSERT INTO request_comments (comment_id, request_id) VALUES
    (501, 101), (502, 101), (503, 101);

-- Учебные категории обращений из разделов подарков и деклараций.
CREATE TEMP TABLE category_codes (
    source_name TEXT NOT NULL,
    code_id INTEGER NOT NULL,
    code_title TEXT NOT NULL,
    PRIMARY KEY (source_name, code_id)
);
CREATE TEMP TABLE request_codes (
    request_id INTEGER NOT NULL REFERENCES compliance_requests (request_id),
    source_name TEXT NOT NULL,
    code_id INTEGER NOT NULL,
    PRIMARY KEY (request_id, source_name, code_id),
    FOREIGN KEY (source_name, code_id)
        REFERENCES category_codes (source_name, code_id)
);
INSERT INTO category_codes (source_name, code_id, code_title) VALUES
    ('gifts', 1, 'Подарок'),
    ('declarations', 1, 'Декларация');
INSERT INTO request_codes (request_id, source_name, code_id) VALUES
    (101, 'gifts', 1);

-- Q01: первое INNER JOIN. Ожидается 3 строки:
-- Марина | 101; Марина | 102; Данияр | 103.
SELECT e.employee_name, r.request_id
FROM employees AS e
INNER JOIN compliance_requests AS r ON r.employee_id = e.employee_id
ORDER BY r.request_id;

-- Q02: цепочка INNER JOIN. Ожидается 3 строки:
-- Марина | 101 | 1001 | confirmed
-- Марина | 101 | 1002 | possible
-- Марина | 102 | 1003 | dismissed
SELECT e.employee_name, r.request_id, f.flag_id, f.status
FROM employees AS e
INNER JOIN compliance_requests AS r ON r.employee_id = e.employee_id
INNER JOIN request_flags AS f ON f.request_id = r.request_id
ORDER BY r.request_id, f.flag_id;

-- Q03: промежуточный результат первого LEFT JOIN. Ожидается 4 строки:
-- Марина | 101; Марина | 102; Данияр | 103; Ольга | NULL.
SELECT e.employee_name, r.request_id
FROM employees AS e
LEFT JOIN compliance_requests AS r ON r.employee_id = e.employee_id
ORDER BY e.employee_id, r.request_id;

-- Q04: оба LEFT JOIN. Ожидается 5 строк:
-- Марина | 101 | 1001; Марина | 101 | 1002; Марина | 102 | 1003;
-- Данияр | 103 | NULL; Ольга | NULL | NULL.
SELECT e.employee_name, r.request_id, f.flag_id
FROM employees AS e
LEFT JOIN compliance_requests AS r ON r.employee_id = e.employee_id
LEFT JOIN request_flags AS f ON f.request_id = r.request_id
ORDER BY e.employee_id, r.request_id, f.flag_id;

-- Q05: намеренная ошибка для отчёта обо всех сотрудниках.
-- Следующий INNER JOIN удаляет Данияра и Ольгу; остаются 3 строки.
SELECT e.employee_name, r.request_id, f.flag_id
FROM employees AS e
LEFT JOIN compliance_requests AS r ON r.employee_id = e.employee_id
INNER JOIN request_flags AS f ON f.request_id = r.request_id
ORDER BY e.employee_id, r.request_id, f.flag_id;

-- Q06: условие подходящей пары в ON. Ожидается 3 строки:
-- 101 | 1001 | confirmed; 102 | NULL | NULL; 103 | NULL | NULL.
SELECT r.request_id, f.flag_id, f.status
FROM compliance_requests AS r
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id AND f.status = 'confirmed'
ORDER BY r.request_id, f.flag_id;

-- Q07: намеренно другой вопрос — условие в WHERE.
-- Остаётся одна строка: 101 | 1001 | confirmed.
SELECT r.request_id, f.flag_id, f.status
FROM compliance_requests AS r
LEFT JOIN request_flags AS f ON f.request_id = r.request_id
WHERE f.status = 'confirmed'
ORDER BY r.request_id, f.flag_id;

-- Q08: неудачная попытка сохранить все обращения.
-- Остаются 101 | 1001 | confirmed и 103 | NULL | NULL; обращение 102 потеряно.
SELECT r.request_id, f.flag_id, f.status
FROM compliance_requests AS r
LEFT JOIN request_flags AS f ON f.request_id = r.request_id
WHERE f.status = 'confirmed' OR f.flag_id IS NULL
ORDER BY r.request_id, f.flag_id;

-- Q09: нет отметок вообще. Результат: 103.
SELECT r.request_id
FROM compliance_requests AS r
LEFT JOIN request_flags AS f ON f.request_id = r.request_id
WHERE f.flag_id IS NULL
ORDER BY r.request_id;

-- Q10: нет подтверждённых отметок. Результат: 102; 103.
SELECT r.request_id
FROM compliance_requests AS r
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id AND f.status = 'confirmed'
WHERE f.flag_id IS NULL
ORDER BY r.request_id;

-- Q11: self join. Результат:
-- Ирина | NULL; Алия | Ирина; Павел | Ирина.
SELECT a.analyst_name, manager.analyst_name AS manager_name
FROM analysts AS a
LEFT JOIN analysts AS manager ON manager.analyst_id = a.manager_id
ORDER BY a.analyst_id;

-- Q12: независимые дочерние связи. Ожидается 2 × 3 = 6 строк:
-- 101 | 1001 | 501; 101 | 1001 | 502; 101 | 1001 | 503;
-- 101 | 1002 | 501; 101 | 1002 | 502; 101 | 1002 | 503.
SELECT r.request_id, f.flag_id, co.comment_id
FROM compliance_requests AS r
INNER JOIN request_flags AS f ON f.request_id = r.request_id
INNER JOIN request_comments AS co ON co.request_id = r.request_id
WHERE r.request_id = 101
ORDER BY f.flag_id, co.comment_id;

-- Q13: диагностический подсчёт расширенного набора.
-- Результат: result_rows=6, unique_flags=2.
SELECT COUNT(*) AS result_rows,
       COUNT(DISTINCT f.flag_id) AS unique_flags
FROM compliance_requests AS r
INNER JOIN request_flags AS f ON f.request_id = r.request_id
INNER JOIN request_comments AS co ON co.request_id = r.request_id
WHERE r.request_id = 101;

-- Q14: намеренно неполный ключ — 2 строки:
-- 101 | Декларация; 101 | Подарок.
SELECT rc.request_id, cat.code_title
FROM request_codes AS rc
INNER JOIN category_codes AS cat ON cat.code_id = rc.code_id
ORDER BY rc.request_id, cat.code_title;

-- Q15: полный составной ключ — 1 строка: 101 | Подарок.
SELECT rc.request_id, cat.code_title
FROM request_codes AS rc
INNER JOIN category_codes AS cat
    ON cat.source_name = rc.source_name AND cat.code_id = rc.code_id
ORDER BY rc.request_id, cat.code_title;

-- Q16: COUNT после LEFT JOIN. Результат request_id | result_rows | flag_count:
-- 101 | 2 | 2; 102 | 1 | 1; 103 | 1 | 0.
SELECT r.request_id,
       COUNT(*) AS result_rows,
       COUNT(f.flag_id) AS flag_count
FROM compliance_requests AS r
LEFT JOIN request_flags AS f ON f.request_id = r.request_id
GROUP BY r.request_id
ORDER BY r.request_id;

-- Q17: знакомый HAVING. Результат: 101 | 2.
SELECT r.request_id, COUNT(f.flag_id) AS flag_count
FROM compliance_requests AS r
LEFT JOIN request_flags AS f ON f.request_id = r.request_id
GROUP BY r.request_id
HAVING COUNT(f.flag_id) >= 2
ORDER BY r.request_id;
