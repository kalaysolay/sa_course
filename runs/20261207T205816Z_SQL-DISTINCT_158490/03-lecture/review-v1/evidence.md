# Evidence предметного ревью

Официальные страницы PostgreSQL 18 из source pack повторно открыты и прочитаны: [Select Lists §7.3.3](https://www.postgresql.org/docs/18/queries-select-lists.html#QUERIES-DISTINCT), [SELECT](https://www.postgresql.org/docs/18/sql-select.html), [LIMIT](https://www.postgresql.org/docs/18/queries-limit.html).

Ограничение PostgreSQL для `SELECT DISTINCT` и сортировки по отсутствующему в выводе выражению дополнительно подтверждено первичным исходным кодом PostgreSQL 18: [parse_clause.c — transformDistinctClause](https://raw.githubusercontent.com/postgres/postgres/REL_18_STABLE/src/backend/parser/parse_clause.c). В этой функции запрещены `ORDER BY`-элементы `resjunk` и задана ошибка о необходимости присутствия выражений сортировки в select list. Это проверка правила по реализации PostgreSQL, а не результат SQLite-пробы.

Все 6 SQL-блоков и 6 дополнительных утверждений из лекции проверены скриптом `sql-check.mjs`. Отчёт — `sql-check.json`. Точный набор результатов совпал с лекцией. SQLite использовался только как независимая проверка данных; запуск PostgreSQL не заявляется.

LO1–LO5 покрыты: природа результата и неизменность таблицы; одно поле и NULL; пары и уникальный ID; фильтр/уникальность/сортировка/лимит; выбор единицы строки и проблема скрытия ошибок данных. Выхода в JOIN, агрегаты или способы удаления дублей нет.

Mermaid содержит шесть объяснённых узлов. Числа и подписи совпадают с данными и текстом: 9 исходных обращений → 4 после WHERE → 4 значения → 3 уникальных → KZ, RU, UZ → KZ, RU. Визуальный рендер проверяется оркестратором во вьюере после сборки.
