# Учебные данные для GROUP BY

Откройте новую учебную сессию PostgreSQL и выполните весь SQL ниже один раз. Затем в этой же сессии запускайте запросы из лекции №65. Временная таблица `checks` доступна только до закрытия этой сессии; после переподключения подготовку нужно повторить. Используйте учебную базу, где у вас есть право создавать временные таблицы.

Набор содержит ровно восемь проверок из лекции. `work_minutes` хранит минуты зафиксированной работы, `NULL` означает незаписанное значение. Это учебный пример, а не каноническая схема Compliance.

```sql
-- Учебный набор лекции 65. Выполните в новой учебной сессии PostgreSQL.
-- Временная таблица существует только в этой сессии. Каноническая БД не нужна.
CREATE TEMP TABLE checks (
    check_id integer PRIMARY KEY,
    check_type text NOT NULL,
    status text NOT NULL,
    work_minutes integer
);

INSERT INTO checks (check_id, check_type, status, work_minutes) VALUES
    (101, 'gift',        'new',        0),
    (102, 'declaration', 'new',        NULL),
    (103, 'gift',        'in_review',  20),
    (104, 'gift',        'in_review',  30),
    (105, 'declaration', 'in_review',  NULL),
    (106, 'gift',        'closed',     40),
    (107, 'declaration', 'closed',     50),
    (108, 'declaration', 'closed',     60);
```
