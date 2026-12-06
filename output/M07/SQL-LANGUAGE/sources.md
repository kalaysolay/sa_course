# Источники и evidence: SQL-LANGUAGE

Проверка: 06.12.2026 (Asia/Qyzylorda). Внешний research разрешён паспортом. Ниже первичная официальная документация PostgreSQL; закреплена версия 18, примеры не требуют её специфических новшеств. `SRC-AUTHOR-MATERIALS`: missing; авторские материалы не читались. Seed passport уточнён брифом без изменения curriculum.

| ID | Утверждение / evidence | Источник и доступность |
|---|---|---|
| S1 | SQL выполняет простые операции над данными; PostgreSQL имеет расширения стандарта. Evidence: Introduction, первый абзац. | [PostgreSQL 18: Introduction](https://www.postgresql.org/docs/18/tutorial-sql-intro.html), available, web-open прочитан. |
| S2 | psql — интерактивный клиент; возможны графический клиент и собственное приложение. Команды psql с обратной косой чертой, например `\q`, не являются SQL. Evidence: начало раздела и абзацы после примеров. | [Accessing a Database](https://www.postgresql.org/docs/18/tutorial-accessdb.html), available, web-open прочитан. |
| S3 | SELECT задаёт извлечение данных; FROM указывает источник; список SELECT задаёт столбцы результата. Способ получения результата зависит от клиента. Evidence: Overview, текст и примеры `SELECT * FROM table1`, `SELECT a, b + c FROM table1`. | [Queries: Overview](https://www.postgresql.org/docs/18/queries-overview.html), available, web-open прочитан. |
| S4 | SQL состоит из команд и лексем; обычно ; завершает команду; команда может занимать несколько строк. Ключевые слова и некавыченные имена нечувствительны к регистру; прописные ключевые слова — конвенция. Одинарные кавычки обозначают строку, двойные — имя; комментарий `--` до конца строки. Evidence: §4.1, §4.1.1, §4.1.2.1, §4.1.5. | [Lexical Structure](https://www.postgresql.org/docs/18/sql-syntax-lexical.html), available, web-open прочитан. На этот источник не выводить подробный справочник; кратко пересказать правила. |
| S5 | Создание и изменение структуры таблиц относится к определению данных, отдельно от изменения строк. Evidence: заключительный обзор главы и оглавление. | [Data Definition](https://www.postgresql.org/docs/18/ddl.html), available, web-open прочитан. |
| S6 | INSERT, UPDATE, DELETE добавляют, изменяют, удаляют данные таблиц. Evidence: обзор главы и названия трёх разделов. | [Data Manipulation](https://www.postgresql.org/docs/18/dml.html), available, web-open прочитан. |
| S7 | UPDATE меняет указанные столбцы подходящих строк; условие WHERE необязательное, без ограничения охват — все строки. Evidence: Synopsis и Description. | [UPDATE](https://www.postgresql.org/docs/18/sql-update.html), available, web-open прочитан. Только объяснение риска, без задания на исполнение. |
| S8 | Существует стандарт SQL ISO/IEC 9075; реализации поддерживают его с особенностями. Evidence: первые абзацы SQL Conformance. | [SQL Conformance](https://www.postgresql.org/docs/18/features.html), available, web-open прочитан. Не нужны даты стандартов и проценты соответствия. |
| S9 | Без явной сортировки порядок строк результата не определён. Evidence: первый абзац §7.5. | [Sorting Rows](https://www.postgresql.org/docs/18/queries-order.html), available, web-open прочитан. Достаточно оговорки, без изучения синтаксиса ORDER BY. |

## Методические оговорки

- Таблица `compliance_request(request_id, employee_id, status)` и строки — оригинальные условные учебные примеры обращений сотрудников внутреннего Compliance; статусы `new`, `in_review`, `closed`. Это не KYC и не источник о канонической модели. Канонических изменений нет.
- Декларативность объяснять через S3: команда описывает желаемые столбцы/источник, не алгоритм перебора; не погружаться в планы СУБД.
- Схема «клиент — SQL — PostgreSQL — результат» — учебный синтез S2–S3, а не заимствованная архитектура Compliance.
- DDL/DML/DQL — вспомогательная классификация; не представлять выделение DQL как универсальное правило стандарта.
- `tutorial-query.html` при web-open недоступен; заменён доступным S3, не цитировать его как прочитанный.
- Prerequisite DB-RELATIONSHIPS указан, но текст предыдущего урока в packet отсутствует. Не заявлять проверку его содержания; достаточно доступного напоминания о таблицах/связях.
- Короткий чеклист подготовки запроса и задания на чтение — методические рекомендации, не правило SQL-стандарта.
