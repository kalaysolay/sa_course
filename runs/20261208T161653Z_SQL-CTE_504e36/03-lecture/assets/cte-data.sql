-- Лекция 68. Учебный набор Compliance для PostgreSQL 18.
-- Выполняйте целиком в одной сессии: таблицы TEMP существуют только в ней.
-- Подготовка среды, а не предмет текущего урока. Реальные данные не нужны.

CREATE TEMP TABLE employees (
    employee_id INTEGER PRIMARY KEY,
    employee_name TEXT NOT NULL
);

CREATE TEMP TABLE gifts (
    gift_id INTEGER PRIMARY KEY,
    employee_id INTEGER NOT NULL REFERENCES employees(employee_id),
    amount NUMERIC(12, 2) NOT NULL,
    declared_at DATE NOT NULL
);

CREATE TEMP TABLE reviews (
    review_id INTEGER PRIMARY KEY,
    employee_id INTEGER REFERENCES employees(employee_id),
    status TEXT NOT NULL
);

INSERT INTO employees (employee_id, employee_name) VALUES
    (1, 'Айгуль'),
    (2, 'Борис'),
    (3, 'Вера'),
    (4, 'Данияр'),
    (5, 'Елена');

INSERT INTO gifts (gift_id, employee_id, amount, declared_at) VALUES
    (101, 1,  4000, '2026-11-03'),
    (102, 1,  8000, '2026-11-12'),
    (103, 2,  3000, '2026-11-05'),
    (104, 3, 15000, '2026-11-07'),
    (105, 4,  2000, '2026-11-15'),
    (106, 2, 50000, '2026-10-31'),
    (107, 3, 20000, '2026-12-01');

-- NULL в записи 205 намеренно моделирует неизвестного сотрудника при импорте.
INSERT INTO reviews (review_id, employee_id, status) VALUES
    (201, 1, 'open'),
    (202, 1, 'open'),
    (203, 2, 'closed'),
    (204, 4, 'open'),
    (205, NULL, 'open');

-- Проверка загрузки: 5 сотрудников, 7 подарков, 5 проверок.
SELECT 'employees' AS dataset, COUNT(*) AS row_count FROM employees
UNION ALL
SELECT 'gifts', COUNT(*) FROM gifts
UNION ALL
SELECT 'reviews', COUNT(*) FROM reviews;
