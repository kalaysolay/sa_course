# Ответы к практике 67. Более сложные JOIN

Ответы используют [тот же SQL-набор](assets/advanced-join-data.sql) и временные таблицы текущего подключения. Ниже `NULL` обозначен явно; инструмент выполнения SQL может показывать его пустой ячейкой. Допустимы эквивалентные запросы с тем же смыслом и результатом.

## 1. Два шага соединения

Первый шаг:

```sql
SELECT e.employee_name, r.request_id
FROM employees AS e
INNER JOIN compliance_requests AS r
    ON r.employee_id = e.employee_id
ORDER BY r.request_id;
```

Получаем `Марина, 101`; `Марина, 102`; `Данияр, 103`. Каждая строка — существующее обращение с именем сотрудника. Ольги нет, потому что у неё нет обращения.

Второй шаг:

```sql
SELECT e.employee_name, r.request_id, f.flag_id
FROM employees AS e
INNER JOIN compliance_requests AS r
    ON r.employee_id = e.employee_id
INNER JOIN request_flags AS f
    ON f.request_id = r.request_id
ORDER BY r.request_id, f.flag_id;
```

| employee_name | request_id | flag_id |
|---|---:|---:|
| Марина | 101 | 1001 |
| Марина | 101 | 1002 |
| Марина | 102 | 1003 |

Теперь строка — отметка обращения. Две отметки 101 создают две пары; 103 исчезает, потому что у него нет отметки. Общее число строк осталось равным трём, но состав сущностей и детализация изменились.

**Критерии:** оба ключа в `ON` верны, названы все промежуточные и итоговые строки, объяснены повтор 101 и потеря 103. Проверяет LO1.

## 2. Не потерять сотрудника

Исходный запрос потерял Данияра и Ольгу. Последний `INNER JOIN` требует подходящую отметку даже от строки, которую сохранил первый `LEFT JOIN`. Исправляем последнее соединение:

```sql
SELECT e.employee_name, r.request_id, f.flag_id
FROM employees AS e
LEFT JOIN compliance_requests AS r
    ON r.employee_id = e.employee_id
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id
ORDER BY e.employee_id, r.request_id, f.flag_id;
```

| employee_name | request_id | flag_id |
|---|---:|---:|
| Марина | 101 | 1001 |
| Марина | 101 | 1002 |
| Марина | 102 | 1003 |
| Данияр | 103 | NULL |
| Ольга | NULL | NULL |

Две строки 101 отражают разные отметки; это ожидаемая детализация. У Данияра сохранено обращение без отметки, у Ольги — сотрудник без обращения.

**Критерии:** все три сотрудника сохранены, получены ровно эти пять строк, два разных случая `NULL` различены, повтор 101 объяснён. Проверяет LO2.

## 3. Подтверждённая отметка при наличии

Ограничение состояния должно определять подходящую пару в `ON`:

```sql
SELECT r.request_id, f.flag_id, f.status
FROM compliance_requests AS r
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id
   AND f.status = 'confirmed'
ORDER BY r.request_id, f.flag_id;
```

Результат: `101, 1001, confirmed`; `102, NULL, NULL`; `103, NULL, NULL`. Отклонённая отметка 102 не считается подходящей, поэтому обращение сохраняется с `NULL` справа.

Вариант с `OR` даёт другой результат:

```sql
SELECT r.request_id, f.flag_id, f.status
FROM compliance_requests AS r
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id
WHERE f.status = 'confirmed' OR f.flag_id IS NULL
ORDER BY r.request_id, f.flag_id;
```

Останутся `101, 1001, confirmed` и `103, NULL, NULL`. У 102 при соединении уже нашлась отметка 1003: состояние `dismissed`, идентификатор не `NULL`. Строка не удовлетворяет ни одной части `WHERE`. После её удаления новое сохранение обращения не происходит. Исходный запрос без `OR` оставлял только 101.

**Критерии:** фильтр перенесён в `ON`, исправленный результат содержит все три обращения, отдельно объяснено исчезновение 102 в варианте с `OR`. Проверяет LO2.

## 4. Два разных отсутствия

Нет отметок вообще:

```sql
SELECT r.request_id
FROM compliance_requests AS r
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id
WHERE f.flag_id IS NULL
ORDER BY r.request_id;
```

Результат — **103**. У 102 отметка есть, хотя и отклонённая.

Нет подтверждённых отметок:

```sql
SELECT r.request_id
FROM compliance_requests AS r
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id
   AND f.status = 'confirmed'
WHERE f.flag_id IS NULL
ORDER BY r.request_id;
```

Результат — **102 и 103**. Вторая версия ищет отсутствие пары нужного состояния. `flag_id` обязателен у существующей отметки, поэтому годится для проверки отсутствия. Необязательное пояснение не годится: оно может быть пустым и при существующей записи. Проверять отсутствие значения нужно через `IS NULL`.

**Критерии:** два правильных набора, фильтр состояния в `ON` второй версии, обязательный ключ в `IS NULL`, понятное объяснение различия вопросов. Проверяет LO3.

## 5. Офицер и руководитель

```sql
SELECT a.analyst_name, manager.analyst_name AS manager_name
FROM analysts AS a
LEFT JOIN analysts AS manager
    ON manager.analyst_id = a.manager_id
ORDER BY a.analyst_id;
```

Результат: `Ирина, NULL`; `Алия, Ирина`; `Павел, Ирина`. Псевдоним `a` обозначает текущего офицера, `manager` — человека в роли его руководителя. `LEFT JOIN` сохраняет Ирину без руководителя. Условие `manager.analyst_id = a.analyst_id` соединило бы каждого человека с самим собой. Отдельного ключевого слова `SELF JOIN` нет.

**Критерии:** два разных псевдонима, правильное использование `a.manager_id`, Ирина сохранена, смысл ошибочного условия объяснён. Проверяет LO4.

## 6. Отметки и комментарии

У 101 две отметки и три комментария. Каждой отметке подходят все комментарии этого обращения, поэтому получается шесть строк-пар. Проверка чисел:

```sql
SELECT COUNT(*) AS result_rows,
       COUNT(DISTINCT f.flag_id) AS unique_flags,
       COUNT(DISTINCT co.comment_id) AS unique_comments
FROM compliance_requests AS r
INNER JOIN request_flags AS f
    ON f.request_id = r.request_id
INNER JOIN request_comments AS co
    ON co.request_id = r.request_id
WHERE r.request_id = 101;
```

Результат: **result_rows = 6, unique_flags = 2, unique_comments = 3**. Обращение при этом одно. Если нужны только отметки, уберите соединение с комментариями: оно не помогает ответить на вопрос отчёта.

Все шесть комбинаций `request_id, flag_id, comment_id` различны, поэтому `SELECT DISTINCT` этих полей ничего не удалит. `COUNT(DISTINCT f.flag_id)` отвечает на конкретный вопрос о количестве разных отметок. Для суммы такой перенос не работает: две разные записи по 100 должны дать 200, а `SUM(DISTINCT amount)` оставит одно значение 100.

**Критерии:** названы 6, 2 и 3 и смысл строки-пары; предложено убрать ненужную ветвь; объяснены границы обоих вариантов `DISTINCT`. Проверяет LO5.

## 7. Полный ключ категории

Неполное условие находит две категории с кодом 1. Категория «Декларация» ложная: у обращения указан раздел `gifts`. Полное условие сравнивает обе части ключа:

```sql
SELECT rc.request_id, cat.code_title
FROM request_codes AS rc
INNER JOIN category_codes AS cat
    ON cat.source_name = rc.source_name
   AND cat.code_id = rc.code_id
ORDER BY rc.request_id, cat.code_title;
```

Результат — **101, Подарок**. `DISTINCT` не задаёт нужный раздел справочника и не заменяет отсутствующее равенство в `ON`.

**Критерии:** названа ложная категория, сравнены `source_name` и `code_id`, получена одна правильная строка. Проверяет LO5.

## 8. Учебный отчёт Compliance

Начинаем с существующих обращений. Внешний ключ сотрудника обязателен в учебной модели, поэтому имя присоединяем через `INNER JOIN`. Отметки могут отсутствовать, поэтому для них нужен `LEFT JOIN`.

```sql
SELECT r.request_id, e.employee_name,
       COUNT(*) AS result_rows,
       COUNT(f.flag_id) AS flag_count
FROM compliance_requests AS r
INNER JOIN employees AS e
    ON e.employee_id = r.employee_id
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id
GROUP BY r.request_id, e.employee_name
ORDER BY r.request_id;
```

| request_id | employee_name | result_rows | flag_count |
|---:|---|---:|---:|
| 101 | Марина | 2 | 2 |
| 102 | Марина | 1 | 1 |
| 103 | Данияр | 1 | 0 |

После группировки строка означает одно обращение. У 103 сохранена строка с `NULL` справа: `COUNT(*)` считает её, `COUNT(f.flag_id)` не считает отсутствующий идентификатор. Поэтому числом отметок является `flag_count`.

Оставляем обращения с двумя и более отметками:

```sql
SELECT r.request_id, e.employee_name,
       COUNT(f.flag_id) AS flag_count
FROM compliance_requests AS r
INNER JOIN employees AS e
    ON e.employee_id = r.employee_id
LEFT JOIN request_flags AS f
    ON f.request_id = r.request_id
GROUP BY r.request_id, e.employee_name
HAVING COUNT(f.flag_id) >= 2
ORDER BY r.request_id;
```

Результат — **101, Марина, 2**. Три контрольных наблюдения для основного отчёта:

- Есть все три существующих обращения 101, 102 и 103, каждое ровно один раз после группировки.
- Обращение 103 сохранено с количеством отметок 0.
- Ольга не образует отдельную строку: у неё нет обращения, а отчёт построен по обращениям.

**Критерии:** правильная детализация и ключи, три строки основного отчёта с верными количествами, ноль для 103, правильный `HAVING`, три содержательных контрольных наблюдения. Проверяет LO1, LO2 и LO5. Канонические документы проекта не меняются.

## Карта покрытия

| Результат обучения | Что проверяем | Задания |
|---|---|---|
| LO1 | Цепочка трёх таблиц и смысл строки | 1, 8 |
| LO2 | Сохранение строк, цепочки LEFT JOIN, ON/WHERE | 2, 3, 8 |
| LO3 | Отсутствие подходящей связи по обязательному ключу | 4 |
| LO4 | Две роли одной таблицы | 5 |
| LO5 | Размножение строк, полный ключ и правильный COUNT | 6, 7, 8 |
