# Ответы и разбор. Практика 65

Используется тот же набор из восьми строк из [практики](exercises.md). Средние показаны без дополнительных дробных нулей.

## Q1. Смысл строки

Одна строка — одна существующая комбинация статуса и типа. Ключи: `status, check_type`; получится **шесть строк**. Номер проверки в ключ не входит: два подарка в работе, 103 и 104, должны попасть в одну строку отчёта. Ключ с уникальным ID дал бы восемь отдельных групп.

## Q2. Порядок по смыслу

`FROM → WHERE → GROUP BY/агрегаты → SELECT → ORDER BY`.

Декларации исключаются в `WHERE`, до группировки и расчёта показателей. Агрегаты будут учитывать только оставшиеся подарки. Это логическая модель чтения запроса, а не физический план выполнения СУБД.

## Q3. Список статусов

```sql
SELECT DISTINCT status
FROM checks
ORDER BY status;
```

Результат: `closed`, `in_review`, `new`. `DISTINCT` ясно выражает получение разных значений без показателей. Группировка без агрегатов тоже допустима для такого списка, но не обязательна. Сам `GROUP BY` не гарантирует порядок — для этого нужен `ORDER BY`.

## Q4. По статусам

```sql
SELECT status,
       COUNT(*) AS checks_count,
       SUM(work_minutes) AS recorded_minutes
FROM checks
GROUP BY status
ORDER BY status;
```

| status | checks_count | recorded_minutes |
| --- | ---: | ---: |
| closed | 3 | 150 |
| in_review | 3 | 50 |
| new | 2 | 0 |

Сверка: `3 + 3 + 2 = 8` проверок; `150 + 50 + 0 = 200` записанных минут. Сумма `50` для проверок в работе — сумма двух известных значений 20 и 30. Она не доказывает, что третья проверка не требовала работы.

## Q5. По статусу и типу

```sql
SELECT status, check_type,
       COUNT(*) AS checks_count,
       SUM(work_minutes) AS recorded_minutes
FROM checks
GROUP BY status, check_type
ORDER BY status, check_type;
```

| status | check_type | checks_count | recorded_minutes |
| --- | --- | ---: | ---: |
| closed | declaration | 2 | 110 |
| closed | gift | 1 | 40 |
| in_review | declaration | 1 | NULL |
| in_review | gift | 2 | 50 |
| new | declaration | 1 | NULL |
| new | gift | 1 | 0 |

Всего шесть строк. `closed/declaration` объединяет 107 и 108: `50 + 60 = 110`. `in_review/declaration` и `new/declaration` имеют по одной проверке, но ни одного известного значения времени, поэтому сумма — `NULL`. В `new/gift` ноль записан явно, поэтому сумма равна нулю. Это разные состояния данных.

## Q6. Только декларации

```sql
SELECT status,
       COUNT(*) AS checks_count,
       SUM(work_minutes) AS recorded_minutes
FROM checks
WHERE check_type = 'declaration'
GROUP BY status
ORDER BY status;
```

В расчёт входят 102, 105, 107 и 108.

| status | checks_count | recorded_minutes |
| --- | ---: | ---: |
| closed | 2 | 110 |
| in_review | 1 | NULL |
| new | 1 | NULL |

При замене фильтра на `WHERE check_id < 0` не останется ни одной исходной строки. Обычный `GROUP BY status` вернёт **ноль строк**, а не три строки с нулями. Отсутствующая группа не создаётся автоматически.

## Q7. Лишний номер

```sql
SELECT status, COUNT(*) AS checks_count
FROM checks
GROUP BY status
ORDER BY status;
```

| status | checks_count |
| --- | ---: |
| closed | 3 |
| in_review | 3 |
| new | 2 |

Для группы `closed` существуют три номера: 106, 107, 108. Исходный запрос не определял, какой поставить в единственную строку статуса. Убираем `check_id` из `SELECT`, сохраняя смысл сводки. Если добавить ID в ключ, каждая проверка образует отдельную группу: **восемь строк с `COUNT(*) = 1`**. Такой запрос уже не отвечает на вопрос о количестве по статусу.

## Q8. Пропуски и правило среднего

```sql
SELECT status,
       COUNT(*) AS checks_count,
       COUNT(work_minutes) AS checks_with_time,
       AVG(work_minutes) AS avg_recorded_minutes
FROM checks
WHERE status = 'in_review'
GROUP BY status
ORDER BY status;
```

| status | checks_count | checks_with_time | avg_recorded_minutes |
| --- | ---: | ---: | ---: |
| in_review | 3 | 2 | 25 |

Три исходные проверки: 103, 104, 105. Время записано у двух: `(20 + 30) / 2 = 25`. `COUNT(*)` считает все три строки; `COUNT(work_minutes)` учитывает только два известных значения. У нуля значение известно, поэтому ноль был бы учтён.

Рабочее уточнение: «В трёх проверках время равно 20, 30 и NULL. Показывать 25 минут по двум известным значениям или около 16,67 минуты, считая третью проверку нулевой? Что означает незаписанное время?» До согласования правила следует показывать полноту данных рядом со средним и явно подписывать расчёт по известным значениям. Молчаливая подмена `NULL` нулём изменила бы смысл показателя. Ответ «как обычно» не выбирает одно из двух правил.

## Q9. Приёмка сводки Compliance

Одна строка — один тип **закрытых** проверок. Популяция: 106, 107, 108. Количество измеряется в проверках, сумма и среднее — в минутах записанной работы. Среднее считается по известным значениям; в этой популяции пропусков нет.

```sql
SELECT check_type,
       COUNT(*) AS checks_count,
       SUM(work_minutes) AS recorded_minutes,
       AVG(work_minutes) AS avg_recorded_minutes
FROM checks
WHERE status = 'closed'
GROUP BY check_type
ORDER BY check_type;
```

| check_type | checks_count | recorded_minutes | avg_recorded_minutes |
| --- | ---: | ---: | ---: |
| declaration | 2 | 110 | 55 |
| gift | 1 | 40 | 40 |

Пример критериев приёмки:

- В расчёт входят только проверки 106, 107, 108 со статусом `closed`.
- Результат содержит ровно две строки, по одной на тип, без отдельного номера проверки.
- Количества равны 2 и 1, суммарно 3; для деклараций учтены обе проверки 107 и 108.
- Суммы равны 110 и 40 минутам, суммарно 150.
- Средние равны `110 / 2 = 55` и `40 / 1 = 40` минутам; пропуски не трактуются молча как ноль.
- Порядок задан явно: `declaration`, затем `gift`.

Достаточно любых четырёх независимых проверяемых критериев, если SQL и ожидаемый результат корректны, смысл строки, популяция и единицы явно определены. Каноническая документация проекта здесь не меняется.
