# Ответы к практике 69. INSERT

Каждое задание независимо от лекции и других заданий. Для каждого исполняемого сценария откройте новое соединение с отдельной учебной базой PostgreSQL и выполните только секцию «Подготовка» из [SQL-стенда](assets/insert-lab.sql), включая её завершающий `COMMIT`. Основной сценарий файла не выполняйте. В исходном состоянии есть сотрудники `101` и `102`; заявок и заданий нет. Все команды одного сценария выполняются в том же соединении. Временные таблицы другого соединения недоступны.

Для удачных сценариев используйте `BEGIN` и в конце `ROLLBACK`. Для ожидаемой ошибки выполните `BEGIN`, ошибочную команду и затем отдельно `ROLLBACK`; если клиент остановился, отправьте отмену вручную. Не продолжайте работу в прерванной транзакции. Проверяйте id по фактическому `RETURNING`, а не по угаданному числу. Задания 1–3 можно выполнить без запуска SQL.

Решения ниже относятся только к учебному пакету. Они не меняют канонические документы Compliance. Сравнивайте наборы строк; порядок `RETURNING` не гарантируется.

## 1. Порядок столбцов

Значения сопоставляются слева направо: counterparty получит K69-001, request_code — Каппа. Оба текстовые, поэтому типы могут не обнаружить ошибку. Исправление: VALUES ('Каппа', 'K69-001', 101) либо перестановка списка столбцов. INSERT добавляет новую строку, не исправляет существующую.

Явный список столбцов делает соответствие проверяемым; он не исправляет ошибку порядка автоматически.

Наблюдаемые критерии:

- Названы оба фактически записываемых значения.
- Исправление сохраняет правильную позицию employee_id.
- Добавление отличено от изменения существующей строки.

## 2. DEFAULT, NULL и пустая строка

Пропуск status и DEFAULT дают new. Явный NULL в status вызывает NOT NULL, не заменяется на new. В comment разрешён NULL; пустая строка тоже допустима, но является текстовым значением, а не отсутствием значения.

Default выбирает значение по правилу столбца; NULL задаёт отсутствие значения и затем проверяется ограничениями.

Наблюдаемые критерии:

- Правильно предсказаны все пять вариантов.
- Не обещана подстановка default вместо явного NULL.
- Пустая строка отделена от NULL.

## 3. RETURNING и отмена

Заявка отменена. RETURNING показал значения вставленной строки внутри открытой транзакции, но не был COMMIT. Следующий id не обязан совпасть, пропуски допустимы. MAX(id) может относиться к чужой вставке; нужный id получают из RETURNING своей команды.

Наблюдение результата команды и фиксация транзакции — разные события.

Наблюдаемые критерии:

- Указано отсутствие заявки после ROLLBACK.
- RETURNING не приравнен к COMMIT.
- Нет требования непрерывности id и поиска своего id через MAX.

## 4. Одна заявка

BEGIN; INSERT с явными request_code, employee_id, counterparty и RETURNING request_id, request_code, status, comment; SELECT по request_code; ROLLBACK. До отмены одна строка, status=new, comment=NULL; после отмены 0 заявок.

Пропущены identity и столбцы с подходящим default/допустимым NULL. Проверяется бизнес-номер и фактически возвращённый id.

```sql
BEGIN;

INSERT INTO insert_requests (request_code, employee_id, counterparty)
VALUES
    ('EX69-004', 102, 'Сигма')
RETURNING request_id, request_code, status, comment;

SELECT request_code, employee_id, counterparty, status, comment
FROM insert_requests
WHERE request_code='EX69-004';

ROLLBACK;

SELECT COUNT(*)::int AS after_rollback
FROM insert_requests;
```

Наблюдаемые критерии:

- Одна правильная строка до отмены, сотрудник 102.
- Возвращены фактический id, new и NULL; id не рассчитан вручную.
- После ROLLBACK заявок 0.

## 5. Две заявки одним INSERT

Две группы VALUES по пять значений. Первая содержит DEFAULT и NULL, вторая явные in_review и комментарий. RETURNING содержит две строки; проверочный SELECT с ORDER BY request_code показывает ожидаемые значения. ROLLBACK отменяет обе.

Список столбцов общий для всех строк; значения по умолчанию выбираются отдельно для каждой строки.

```sql
BEGIN;

INSERT INTO insert_requests (request_code, employee_id, counterparty, status, comment)
VALUES
    ('EX69-005A',101,'Тета',DEFAULT,NULL),
    ('EX69-005B',102,'Йота','in_review','Передана офицеру')
RETURNING request_code,status,comment;

SELECT request_code,status,comment
FROM insert_requests
ORDER BY request_code;

ROLLBACK;

SELECT COUNT(*)::int AS after_rollback
FROM insert_requests;
```

Наблюдаемые критерии:

- Выполнен один INSERT с двумя строками и пятью значениями в каждой.
- A=new/NULL, B=in_review/Передана офицеру.
- После отмены строк 0; порядок RETURNING не используется как гарантия.

## 6. Задания из выборки

Источник new содержит A и B. INSERT INTO insert_review_tasks (request_id) SELECT request_id FROM insert_requests WHERE status='new' RETURNING ... создаёт 2 задания queued. Все 3 исходные заявки остаются. Источник status=closed пуст, вторая вставка добавляет 0 строк без ошибки. После ROLLBACK заявок и заданий 0.

Результат SELECT задаёт число новых строк; он не перемещает исходные строки. Фильтр с отсутствующим статусом допустим для чтения и возвращает пустой набор.

```sql
BEGIN;

INSERT INTO insert_requests (request_code,employee_id,counterparty,status)
VALUES
    ('EX69-006A',101,'Лотос','new'),
    ('EX69-006B',102,'Вектор','new'),
    ('EX69-006C',101,'Фокус','in_review');

SELECT request_id,request_code
FROM insert_requests
WHERE status='new'
ORDER BY request_code;

INSERT INTO insert_review_tasks (request_id)
SELECT request_id
FROM insert_requests
WHERE status='new'
RETURNING task_id,request_id,task_status;

SELECT r.request_code,t.task_status
FROM insert_review_tasks t
JOIN insert_requests r ON r.request_id=t.request_id
ORDER BY r.request_code;

INSERT INTO insert_review_tasks (request_id)
SELECT request_id
FROM insert_requests
WHERE status='closed'
RETURNING task_id;

SELECT COUNT(*)::int AS request_count
FROM insert_requests;

SELECT COUNT(*)::int AS task_count
FROM insert_review_tasks;

ROLLBACK;

SELECT COUNT(*)::int AS requests_after
FROM insert_requests;

SELECT COUNT(*)::int AS tasks_after
FROM insert_review_tasks;
```

Наблюдаемые критерии:

- Предварительный SELECT показывает именно A и B.
- Созданы 2 задания queued, заявок остаётся 3.
- Пустой источник добавляет 0 строк без ошибки.
- После отмены обе таблицы пусты.

## 7. Диагностика ограничений

Соответственно PRIMARY KEY, UNIQUE, NOT NULL, FOREIGN KEY, CHECK. Проверяют личность сотрудника, факт предыдущей заявки/правило повтора, обязательное название, существование/правильность сотрудника, словарь статусов. Ограничения не отключают ради прохождения запроса; запрашивают конкретный запрос, значения, точную ошибку, нужный бизнес-результат, сверяют правило и данные.

Ошибка указывает на нарушенное правило. Нужно найти причину в данных или согласовать изменение требования, а не скрыть нарушение.

Ожидаемые отказы:

- `primary_key`: SQLSTATE `23505`.
- `unique_code`: SQLSTATE `23505`.
- `not_null`: SQLSTATE `23502`.
- `foreign_key`: SQLSTATE `23503`.
- `check`: SQLSTATE `23514`.

Перед каждой ошибочной командой — `BEGIN`, после отказа — `ROLLBACK`. Для повтора номера предварительная успешная вставка должна быть зафиксирована до начала этой проверки.

Наблюдаемые критерии:

- Все пять отказов сопоставлены правильным ограничениям.
- Для каждого есть конкретная проверка или исправление данных.
- Предложено рабочее действие в ответ на давление отключить проверку.

## 8. Ошибка в одной строке набора

Первая команда целиком отклонена FOREIGN KEY, частичной строки A нет. После ошибки нужен ROLLBACK перед дальнейшими запросами; SELECT после отмены показывает 0. Исправленная команда создаёт 2 строки, обе new; после её ROLLBACK снова 0.

Атомарность обычного INSERT не позволяет сохранить только правильную часть одной команды. Пустое состояние после ROLLBACK дополняется проверкой атомарности самой команды отдельным исполняемым self-check.

```sql
BEGIN;

INSERT INTO insert_requests (request_code,employee_id,counterparty)
VALUES
    ('EX69-008A',101,'Проверка'),
    ('EX69-008B',102,'Проверка')
RETURNING request_code,employee_id,status;

SELECT request_code,employee_id,status
FROM insert_requests
ORDER BY request_code;

ROLLBACK;

SELECT COUNT(*)::int AS after_rollback
FROM insert_requests;
```

Ожидаемые отказы:

- `multirow_foreign_key`: SQLSTATE `23503`.

Перед каждой ошибочной командой — `BEGIN`, после отказа — `ROLLBACK`. Для повтора номера предварительная успешная вставка должна быть зафиксирована до начала этой проверки.

Наблюдаемые критерии:

- Не обещано частичное сохранение A.
- Ошибка названа FOREIGN KEY, дальнейшая работа начинается после ROLLBACK.
- Исправленная команда создаёт 2 строки с правильными сотрудниками и отменяется.

## 9. Учебная загрузка и контроль повторного запуска

До отмены 3 заявки, 2 new; задания queued только для P69-A и P69-B. После ROLLBACK 0/0. Повтор загрузки заявок с теми же кодами нарушит UNIQUE request_code, повтор создания заданий для тех же заявок — UNIQUE request_id. Без подобных ограничений повтор мог бы добавить дубликаты. При потерянном ответе выясняют состояние транзакции и ищут по бизнес-номерам, не отправляют команду вслепую. Предварительный SELECT не гарантирует отсутствие параллельной вставки. Не использовать MAX(id)+1, ON CONFLICT и изменение canonical.

Кейс объединяет корректное добавление, выбор источника, наблюдаемую проверку и осмысленное отношение к повтору. Решение остаётся учебным материалом пакета.

```sql
BEGIN;

INSERT INTO insert_requests (request_code,employee_id,counterparty,status,comment)
VALUES
    ('P69-A',101,'Омега',DEFAULT,NULL),
    ('P69-B',102,'Лямбда',DEFAULT,NULL),
    ('P69-C',101,'Му','in_review','Передана офицеру')
RETURNING request_id,request_code,status;

SELECT request_code,employee_id,counterparty,status,comment
FROM insert_requests
ORDER BY request_code;

SELECT request_id,request_code
FROM insert_requests
WHERE status='new'
ORDER BY request_code;

INSERT INTO insert_review_tasks (request_id)
SELECT request_id
FROM insert_requests
WHERE status='new'
RETURNING task_id,request_id,task_status;

SELECT r.request_code,t.task_status
FROM insert_review_tasks t
JOIN insert_requests r ON r.request_id=t.request_id
ORDER BY r.request_code;

SELECT COUNT(*)::int AS request_count
FROM insert_requests;

SELECT COUNT(*)::int AS task_count
FROM insert_review_tasks;

ROLLBACK;

SELECT COUNT(*)::int AS requests_after
FROM insert_requests;

SELECT COUNT(*)::int AS tasks_after
FROM insert_review_tasks;
```

Наблюдаемые критерии:

- 3 заявки с правильными сотрудниками и статусами, id выдаёт база.
- До INSERT SELECT зафиксированы ожидаемые коды P69-A/P69-B и число 2.
- Через JOIN показаны 2 задания queued; C исключена, исходных заявок 3.
- После ROLLBACK 0 заявок и 0 заданий.
- Порядок повторного запуска учитывает бизнес-ключи, ограничения, состояние транзакции и конкуренцию.

## Карта покрытия

| Результат обучения | Задания |
| --- | --- |
| SQL-INSERT-LO1 | SQL-INSERT-K1, SQL-INSERT-A4, SQL-INSERT-P9 |
| SQL-INSERT-LO2 | SQL-INSERT-K2, SQL-INSERT-A4, SQL-INSERT-A5, SQL-INSERT-A8, SQL-INSERT-P9 |
| SQL-INSERT-LO3 | SQL-INSERT-A6, SQL-INSERT-P9 |
| SQL-INSERT-LO4 | SQL-INSERT-K3, SQL-INSERT-A4, SQL-INSERT-A5, SQL-INSERT-A6, SQL-INSERT-A7, SQL-INSERT-A8, SQL-INSERT-P9 |

Состав: 3 задания на понимание, 5 на применение, 1 сквозной кейс. Все четыре результата обучения проверены; у каждого задания есть ответ, объяснение и критерии.

