-- Лекция 66. HAVING. Учебные данные внутренней Compliance-системы.
-- Одна строка — одно обращение сотрудника.
-- Выполните файл один раз в отдельном учебном подключении PostgreSQL.
-- Таблица временная: доступна в текущем подключении до его закрытия.
-- needs_review = ожидает ручной проверки; closed = закрыто.
-- risk_score — условный учебный балл; NULL = неизвестен.

CREATE TEMP TABLE compliance_requests (
    request_id integer PRIMARY KEY,
    employee_id integer NOT NULL,
    status text NOT NULL,
    risk_score integer
);

INSERT INTO compliance_requests (request_id, employee_id, status, risk_score)
VALUES
    (1, 101, 'needs_review', 80),
    (2, 101, 'needs_review', 60),
    (3, 101, 'closed', 30),
    (4, 102, 'needs_review', 90),
    (5, 102, 'closed', 20),
    (6, 103, 'needs_review', 90),
    (7, 103, 'needs_review', NULL),
    (8, 103, 'needs_review', 50),
    (9, 104, 'closed', 10);

-- Исходные данные: 9 строк.
SELECT request_id, employee_id, status, risk_score
FROM compliance_requests
ORDER BY request_id;

-- После WHERE: обращения 1, 2, 4, 6, 7 и 8.
SELECT request_id, employee_id, status, risk_score
FROM compliance_requests
WHERE status = 'needs_review'
ORDER BY request_id;

-- Группы до HAVING: (101, 2), (102, 1), (103, 3).
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
ORDER BY employee_id;

-- Не менее двух: (101, 2), (103, 3).
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 2
ORDER BY employee_id;

-- Более двух: только (103, 3).
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) > 2
ORDER BY employee_id;

-- Отбор по баллу меняет считаемые обращения: (101, 1), (102, 1), (103, 1).
SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review' AND risk_score >= 80
GROUP BY employee_id
ORDER BY employee_id;

-- Все строки и заполненные баллы: (101, 2, 2), (102, 1, 1), (103, 3, 2).
SELECT employee_id,
       COUNT(*) AS review_count,
       COUNT(risk_score) AS scored_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
ORDER BY employee_id;

-- Средние известные баллы: (101, 70), (102, 90), (103, 70).
SELECT employee_id, AVG(risk_score) AS average_known_score
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
ORDER BY employee_id;
