# Интерактивные уроки — проверка готовности к реализации

Дата: 2026-11-28. Baseline: 1.2, implementation-ready. Упрощённая SQL-модель принята пользователем: один учебный PostgreSQL на том же VPS, schema+role на session. Проверка документов выполнена тем же автором; это не независимый аудит безопасности.

**Вывод:** начинать реализацию по этапам можно. Блокирующих продуктовых вопросов не оставлено: ниже зафиксированы решения вместо прежних неопределённых формулировок. Безопасность ещё не реализована и не доказана; испытания runtime и конкретный deployment остаются обязательными условиями включения функции, а не поводом остановить этап 1.

Backend build, 39 portal tests и сборка 24 admin screens ниже относятся к исходному коду при первой проверке 2026-11-28; baseline 1.2 меняет документацию, не реализует runtime.

Основные документы: [спецификация](interactive-lessons-spec.md), [контракты](interactive-lessons-contracts.md), [защита](interactive-lessons-protection.md), [критический разбор](interactive-lessons-review.md). Это дополнение закрывает обнаруженные неоднозначности; при коллизии технических подробностей применять решения baseline 1.2 ниже. Новые изменения требований после начала разработки фиксируются явно, не через трактовку старого макета.

## 1. Найденные недоговорённости и принятые решения

| ID | Что было недостаточно определено | Решение baseline 1.2 |
|---|---|---|
| RD-01 | SQL parser и точная разрешённая поверхность | JSQLParser 5.4 + fail-closed AST allowlist; перечень ниже. Parser работает в отдельном ограниченном процессе runner, не в request thread основного app |
| RD-02 | Как обеспечить writable storage quota | Один общий ограниченный PostgreSQL: size-limited tmpfs на весь PGDATA/WAL/temp, memory включает tmpfs. Отдельная схема имеет учёт/мягкий порог, но не собственный cgroup или жёсткую disk quota |
| RD-03 | Где размещать labs | Принято пользователем: тот же VPS, отдельный postgres-labs рядом с основным PostgreSQL. Один учебный экземпляр обслуживает все SQL-сессии через отдельные схемы/роли; отдельный VPS и PG-контейнер на ученика не требуются |
| RD-04 | Чем остановить неподчиняющийся HTTP-handler, не убив всех учеников | REST template также живёт в отдельном sandbox на session. Приватный gateway направляет подписанный context в нужный sandbox; supervisor может уничтожить его независимо от handler |
| RD-05 | Как совместить новые модули и не создать courses↔labs цикл | Публикационный orchestrator в admin; courses → content; labs → courses/content для проверки доступа. Результаты в courses доставляются через transactional outbox, без courses → labs |
| RD-06 | Что происходит при потере события Check passed | Check + completion event фиксируются одной транзакцией; idempotent projection progress по checkId. После crash событие доставляется повторно |
| RD-07 | Check по старому throughOperationId смешивает журнал и новое состояние | Проверять только актуальный barrier сессии; старый cutoff — 409, а не сравнение сегодняшнего state со вчерашним журналом |
| RD-08 | Raw history удаляется через 24h: можно ли снова исполнить прежний operation key | Оставлять компактный idempotency tombstone/hash/outcome до удаления контекста/аккаунта; raw eviction никогда не разрешает повторный side effect |
| RD-09 | Preflight/preview асинхронны, но нет полного способа получить статус | Добавлены GET статуса preflight, список/содержимое releases и GET авторского check; доступ разделён по текущей роли и purpose |
| RD-10 | Версия курса смешана с версией общей Activity | Версия course aggregate меняется только от его метаданных/дочернего документа/ссылок. Library draft имеет собственную version; новая library revision не меняет course до явной замены ссылки |
| RD-11 | Общая форма API без точных defaults, ошибок и автоматического эталона | Зафиксирован HTTP-контракт applications@1 ниже: envelope, ID, paging, media types, validation, приоритет ошибок и bounded referenceActions |
| RD-12 | Не названы поля проверки SQL DML/DDL и способ автоматического прогона | Зафиксированы sql_state/sql_schema, referenceStatements и правила сопоставления ниже. Для DML-фикстуры PK обязателен, проверяется также сохранность остальных строк |
| RD-13 | В документах разные имена feature-флагов | Канонические ключи: features.interactive-lessons-enabled и labs.enabled/rest-enabled/sql-enabled; aliases не используются |
| RD-14 | Enforcement внешнего периметра | Использовать существующий production nginx с rate/connection/body/time limits и приватным app upstream. Caddy — альтернативная схема из deploy-примера, не обязательный дополнительный сервис; нельзя оставить прямой публичный app:8080 |
| RD-15 | Бюджеты SQL | На весь postgres-labs: memory 768 MiB, PGDATA/WAL/temp tmpfs 256 MiB, CPU 0.75; 8 learner schema sessions + 1 checker, максимум 1 learner execution + 1 checker execution. Это стартовые ограничения пилота, не замеры ёмкости |

## 2. SQL: конкретный выбор

### 2.1. Parser и допустимый язык

Зависимость: `com.github.jsqlparser:jsqlparser:5.4`, версия фиксируется в центральном Gradle-конфиге. Релиз подтверждён [официальным release](https://github.com/JSQLParser/JSqlParser/releases/tag/jsqlparser-5.4), POM проверен на Maven Central (HTTP 200). Это выбранный parser, а не обещание поддержки всего PostgreSQL. Новые версии — отдельное изменение с regression corpus.

Parser-helper: отдельный Java 21 process с Xmx 64 MiB и timeout 500ms, supervised runner; эти затраты входят в общий execution budget. Встроенный parser timeout дополняет, но не заменяет прекращение процесса. Unknown AST node/unsupported syntax/parse error отвергаются. Не использовать error recovery с пропуском части текста. После разбора должна остаться ровно одна полная команда PostgreSQL-подмножества, без необработанного suffix; исполняется тот же исходный текст, который прошёл проверку.

V1 разрешает: SELECT, INNER/LEFT/RIGHT/FULL/CROSS JOIN, WHERE, DISTINCT, GROUP BY/HAVING, ORDER BY/LIMIT/OFFSET, нерекурсивный SELECT-only WITH, подзапросы/EXISTS, UNION/UNION ALL, CASE, IS NULL/COALESCE, обычные сравнения, AND/OR/NOT, IN/BETWEEN/LIKE и арифметику. Запись внутри CTE, SELECT INTO, locking clauses, procedural/recursive SQL и оконные конструкции отклоняются в V1. Текстовые/числовые/date literals и CAST допустимы только в поддерживаемые встроенные типы.

Начальный allowlist функций: COUNT, SUM, AVG, MIN, MAX, COALESCE, NULLIF, LOWER, UPPER, LENGTH, TRIM, ABS, ROUND. Для DATE доступны сравнения с date literals; произвольные interval/timezone/system-clock функции не включены. Запрещены квалифицированные/пользовательские функции и неразрешённые operators/casts. Разрешённые relations — fixture/declared-created tables, CTE и aliases; нет SQL-доступа к чужим каталогам/файлам. Схему для UI получает control plane отдельно.

Write допускает INSERT VALUES или INSERT SELECT на разрешённые таблицы, UPDATE и DELETE; schema — простой CREATE TABLE с ограниченными column/PK/UNIQUE/FK/CHECK. INSERT SELECT не использует внешние/генерирующие источники. SQL-DDL запреты из основной спеки сохраняются. Профиль активности может быть уже системного allowlist. Перед выполнением relation/function/statement checks обходят всё дерево, не только верхний node.

Нужны позитивные golden-примеры для каждой разрешённой конструкции и отрицательные для nested/quoted/comment/trailing-statement обходов. Если выбранный parser не разбирает конкретную разрешённую форму, её нельзя молча отправить напрямую: исправить адаптер/версию отдельным изменением до SQL-приёмки.

### 2.2. Один учебный PostgreSQL на том же VPS

**Принято пользователем 2026-11-28, baseline 1.2.** На том же VPS работают основной PostgreSQL приложения и отдельный PostgreSQL 16 в контейнере postgres-labs. Это разные процессы/экземпляры, credentials, data storage и приватные сетевые доступы. Новая database в существующем основном PostgreSQL не соответствует этому решению. Один PostgreSQL на сессию и отдельный lab-host больше не являются требованиями V1.

Учебная БД — analystgym_labs. Каждая learner/author-preview session получает schema `ws_<sessionUuidWithoutHyphens>_e<epoch>` и свою ограниченную login role с тем же безопасным generated identifier. Checker/preflight получает отдельную schema `ck_<checkUuidWithoutHyphens>_e<epoch>` и роль. Уникальный resourceEpoch всего postgres-labs хранится в основной БД и дополнительно входит во внутренний execution context; он не подменяет session epoch. UUID/epoch генерирует сервер; имён/почты ученика в identifiers нет.

Внутри схемы обычные applications, clients и т. п. Имена таблиц/столбцов задаёт FixtureRevision: unquoted lowercase ASCII identifiers, 1–63 bytes, без reserved words. Учебный SQL использует только unqualified table names; applications означает таблицу текущей schema. Ссылки вида training.applications, public.applications, other_schema.applications и database-qualified relations в V1 не разрешены; alias.column и обычные JOIN aliases разрешены. Переписывать текст SQL через regex не требуется: исполняется проверенный исходный текст с установленным сервером search_path текущей schema и pg_catalog. Старое фиксированное имя training из прежней редакции отменено.

**Права — самостоятельная граница.** Search_path не заменяет ACL. Роль имеет NOSUPERUSER/NOCREATEDB/NOCREATEROLE/NOREPLICATION/NOBYPASSRLS/NOINHERIT, CONNECT только к analystgym_labs и не более одного execution connection. Роль получает USAGE и нужные DML-права только на свою schema/tables, CREATE в своей schema только для create_table; нет прав на чужие/checker schemas, PUBLIC CREATE/TEMP, CREATE SCHEMA/DB/ROLE, опасные functions/extensions и control credentials. Ограничить login connections; SET/RESET/ALTER ROLE и изменение search_path недоступны в ученическом AST allowlist. Права/relation resolution проверяются и для вложенных конструкций. Браузер не получает PostgreSQL DSN/password и не подключается к его порту. Доверенный control connection создаёт schema/роль и генерирует seed из validated fixture, без авторского bootstrap SQL.

PGDATA, WAL и query temp всего postgres-labs находятся в одном size-limited tmpfs 256 MiB; /tmp 16 MiB и shared memory 32 MiB ограничены отдельно. Rootfs read-only, контейнер без egress и Docker socket; memory 768 MiB включает tmpfs, container swap отключён. Основной PG использует свой storage; учебное заполнение не должно заполнить его volume. В Docker tmpfs size задаётся явно и входит в memory accounting: [документация](https://docs.docker.com/engine/storage/tmpfs/). Нужен отдельный учёт WAL/logs/tmp, а не только размера таблиц.

Жёсткие CPU/RAM/PID/storage limits действуют на весь учебный экземпляр. На schema есть лимиты допустимых объектов/seed и мягкий storage threshold 8 MiB: trusted accounting до/после операции блокирует дальнейшую запись и предлагает reset при превышении; это не hard quota отдельного пользователя. work_mem также не является пределом памяти всего запроса. На пилоте 8 learner/preview schema sessions и 1 checker; одновременно максимум 1 learner operation и 1 checker, вместе не более 2. Preview/preflight не обходят эти slots. Ресурсный preflight учитывает отдельно main app/PG, executor/parser/supervisor и REST; целевой VPS и фактическая вместимость проверяются нагрузкой.

SQL session создаётся по запуску практики для owner + run + lesson revision + placement. Между Выполнить/Проверить и перезагрузками страницы данные живой schema сохраняются. Reset после подтверждённой остановки удаляет только свою старую schema/роль и создаёт новую с epoch+1 из той же fixture revision. Остальные schema не сбрасываются. Cleanup close/expiry удаляет только известные registry-объекты своей сессии; стартовые TTL — 10 минут idle и 30 минут absolute, reset absolute TTL не продлевает. После expiry — новая session. Текст SQL, checks и progress хранятся отдельно в основной БД.

Независимый supervisor сначала отменяет statement, затем завершает конкретный зарегистрированный backend с проверкой остановки. Связка PID/backend start/session role/resourceEpoch определяется сервером; клиент не передаёт PID. Если индивидуальная остановка не подтверждена к hard deadline, закрыть общий SQL admission и через ограниченный control plane остановить весь postgres-labs; capacity не освобождать до подтверждения. Это аварийный путь. Он прерывает все SQL sessions/checks данного экземпляра: affected operations получают cancelled/technical_error либо outcome_unknown для неопределённой записи; все affected sessions становятся needs_recovery. Ранее сохранённый passed не отзывается. Новые execute/check запрещены до восстановления health, очистки/переинициализации ephemeral data и повышения resourceEpoch. Устаревшие jobs/callbacks отбрасываются по обеим epoch. Нет автоматического replay INSERT/UPDATE/DELETE/CREATE TABLE.

Компромисс принят явно: schema+role изолируют данные, но не CPU/RAM/WAL одного ученика от остальных. OOM/storage exhaustion/restart учебного PG могут прервать чужую SQL-практику; UI показывает техническое восстановление, сохраняет текст/историю. Основной PG не перезапускается этим kill-path. Общий VPS сохраняет конкуренцию за CPU/I/O/память; нулевое влияние на портал не обещается. Жёсткие общие бюджеты и проверка доступности чтения/login при lab-нагрузке обязательны.

### 2.3. Snapshot и проверка

Для REST/DML/DDL Check сессионная очередь устанавливает barrier: под row lock читает lastAcceptedOperationId и сравнивает throughOperationId. Более старый ID → 409 operation_cutoff_conflict; ID из другой среды → 404. До первой операции оба значения null: Check проверяет исходное состояние, пустой журнал сам по себе не даёт passed. Новые команды идут после Check; snapshot state и journal используют одни session epoch/resourceEpoch/cutoff.

SQL snapshot — ограниченный typed export строк и структурного manifest своей schema через доверенный control connection после exclusive barrier. Это не пользовательский dump/script и не повторное исполнение изменяющего SQL. Catalog lookup для checker всегда ограничен registry schema OID; чужие/hidden rows в learner DTO не попадают. SELECT checker исполняет snapshot исходного SQL в отдельной чистой checker schema с отдельной ролью; до трёх fixtures загружаются последовательно в один checker slot. Физический PostgreSQL при этом общий. rows/bytes/deadline ограничены; превышение — технический limit outcome.

## 3. REST: фиксированный template applications@1

Имя author template — `{id:applications,version:1}`; internal resource binding — applications-v1. Это разные сущности, их не подменяет клиент. Platform UUID не используется как ID заявки: ID учебных applications/attachments — положительные int32 в рамках epoch. Удалённые ID в той же epoch не переиспользуются.

| Вопрос | Точное поведение |
|---|---|
| Представление заявки | `{id,client,product,status}`; client 1–120 Unicode code points после trim, product ровно GYM, status NEW/SUBMITTED/APPROVED |
| POST body | client/product обязательны, status назначает сервер NEW; id/status/unknown properties во входе → 422 |
| PUT body | client/product/status обязательны, пропущенные поля → 422; ID в path, во входном body запрещён |
| PATCH | Только application/merge-patch+json; client/product/status можно менять; null для них, id или unknown key → 422 |
| GET collection | `{items:[],page:1,pageSize:20,total:0}`; page 1-based, pageSize 1–100, sort=id либо -id; status по enum, неверное/дублированное scalar-query поле → 400 |
| GET missing | 404; некорректный формат path ID → 400 |
| DELETE | 204 без body, отсутствующий ID → 404; повтор не восстанавливает ресурс |
| submit | POST без body, NEW→SUBMITTED → 200 с заявкой; иной исходный status → 409 |
| Idempotency-Key | 1–128 ASCII символов из `[A-Za-z0-9._:-]`; отсутствие/неверный формат → 400; body canonical сравнивается с типами и значениями |
| JSON | UTF-8; duplicate object keys, malformed/depth overflow → 400; правильный JSON неправильной формы → 422 |
| Media | Application write → application/json; PATCH → merge-patch+json; echo → text/plain, application/xml или application/octet-stream; неподдерживаемое → 415 |
| Accept | Отсутствует, */* или совместимое с ответом значение → обычный ответ; несовместимое → 406; порождённая ошибка JSON описана независимо от возможности отдать требуемый media type |
| Ошибка учебного API | JSON `{code,message,fieldErrors:[{path,message}]}`, response Content-Type application/json; не смешивается с platform envelope `{error:{...}}` |
| Порядок validation | Platform ownership/limits → trusted namespace/auth → method/path → media/JSON/schema/business; Idempotency-Key запись атомарна только после валидного создания |
| Headers | Content-Type, Location для 201, X-Request-Id; platform cookies/служебные подписи не отражаются. Для 401 — WWW-Authenticate по учебной схеме |
| Файлы | Multipart: одна file-part и title 1–120 символов, JPEG/PNG/PDF/plain text по resource allowlist; binary echo не публикует файл на trusted HTML origin |

Raw HTTP response показывает реально полученный статус, доступные безопасные headers и body. Изображённый запрос — реконструкция контролируемого вызова, не wire capture; объяснение заголовков не должно обещать редактирование Host/transport headers. Специфические форматы ошибок/headers фиксируются golden contract tests, не авторским JS.

Bearer выдаётся с scopes read/write; readonly-токен нужен для ожидаемого 403. Basic и API key дают read/write на свою session; none применяется только к выбранному публичному учебному сценарию. Учебные values случайны, TTL не дольше expiresAt/epoch; сервер не принимает их вне signed session context. Не добавлять OAuth-flow под видом генерации bearer.

REST sandbox: отдельный ограниченный container/process group на session, writable state только в bounded tmpfs. Gateway и supervisor вне sandbox. Gateway передаёт только подписанные operation/session/epoch/deadline; ответ checker читает по отдельному control API, недоступному ученику. При неподчиняющемся handler уничтожается sandbox конкретной session, не весь gateway и не основной app. После уничтожения live-state потерян, текст/проверки сохранены, session needs_recovery/expired по фактическому исходу.

### 3.1. Фикстура и авторский эталон REST

REST FixtureRevision содержит applications[] с полями объявленной схемы и attachments[] с applicationId/title/ready assetId. ID уникальны; next ID = max существующих + 1, отсутствие строк означает старт с 1. Лимиты records/bytes/assets применяются до сохранения и загрузки. Fixtures не содержат credentials или произвольных routes/handlers.

Private поле referenceActions[] обязательно для lab.rest: максимум 10 последовательных записей с stepId, authSource и request либо requestSource=starter (взаимоисключающие варианты). Request имеет ту же структурированную форму, что learner command; starter берётся из того же immutable snapshot. Нет loops/retry/скриптов. Системная auth-ссылка session.read либо session.write подставляет временный credentialRef текущего preflight, никогда буквальный секрет; для Basic/API key используется поддерживаемый session credential. Для учебного отказа допускаются none/системный invalid credential fixture. При повторе ключа идемпотентности эталон задаёт два разных действия с одним literal ключом; runner назначает разные platform operation IDs.

Для использования выданного ID разрешён только структурированный binding {targetPath,sourceStepId,responsePointer}: targetPath — разрешённое поле pathParameters/query/JSON body, responsePointer — RFC 6901 pointer ответа уже законченного шага. Значение подставляется целиком с проверкой типа и корректным encoding; нет string interpolation/eval, ссылки вперёд запрещены. Неудачный binding блокирует preflight.

Check rules — конечный allowlist: response_status, response_header (exists/equals), response_json (exists/typed equals), response_schema (зарегистрированная схема template), resource_fields, response_field_equal, intentional_calls, same_idempotency_pair, created_resources. Response selector указывает stepId и occurrence=first/last, по умолчанию last; пары полей используют stepId + responsePointer. intentional_calls фильтрует method/path/stepId и считает разные завершённые platform operations с учебным HTTP-ответом; при необходимости автор задаёт expectedStatus. created_resources считает прирост относительно fixture, а не все исходные строки. same_idempotency_pair требует разные операции, одинаковые key/canonical body и одинаковый ID успешного создания. Для каждого заданного правила редактор показывает человеку его смысл; неизвестный тип не принимается.

Preflight создаёт чистый preview context, исполняет конечный referenceActions, затем запускает тот же Check и сохраняет hash/результат. Без passed эталона публикация блокируется. Эталон и fixture credentials отсутствуют в learner DTO. Ручное прохождение полезно для QA, но не заменяет этот прогон.

## 4. Точные виды закрытых SQL-проверок

`sql_result` остаётся как в контрактах. Имена строковых literals сохраняются с регистром и whitespace. `requiredConstructs` V1 — только inner_join, left_join, group_by, having, exists, cte, union; это публичное требование условия, а не скрытый трюк checker.

Для `capability=data_change` использовать `checks.kind=sql_state`: targetTables, allowedMutationTypes (INSERT/UPDATE/DELETE), changes[] и unchangedOtherRows=true. Каждая строка changes содержит table, changeType insert/update/delete, key по полному PK; для insert — полный expectedRow, для update — expectedValues изменённых полей, для delete — отсутствие ключа. Все затронутые таблицы должны иметь PK; лишняя модификация/иная mutation вне allowlist → incorrect/operation_not_supported по этапу обнаружения. Несколько ожидаемых изменений задаются конечным массивом. ExpectedValues/expectedRow типизированы через Fixture schema, не SQL fragments. Восстановление прежнего состояния другим видом записи не маскирует нарушение: проверяется execution journal.

Для `capability=create_table` использовать `checks.kind=sql_schema`: tables[] с name, columns[] (name/type/nullable/defaultConstant), primaryKey[], unique[][], foreignKeys[] и checks[] из ограниченных структурированных сравнений. allowExtraTables/Columns/Constraints по умолчанию false. Column order проверяется только при явном требовании; constraint names не сравниваются, семантика и порядок колонок ключа сравниваются. Поддерживаемые CHECK шаблоны: сравнение столбца с typed constant и membership в конечном typed enum. Никаких произвольных expressions/functions.

Схема checker и поля сравнения компилируются в JSON Schema/DTO на первом соответствующем этапе, до UI формы. Поле, не представленное схемой и редактором, не объявляется работающей возможностью.

Для query эталон — checks.referenceSql, ровно одна разрешённая SELECT-команда. Для data_change/create_table закрытое поле checks.referenceStatements[] содержит 1–10 команд, по одной на элемент, с последовательным autocommit и всеми ограничениями обычного learner execution. Preflight выполняет их в чистой среде, затем тем же checker проверяет заданный sql_state/sql_schema. Expected-state не берётся на веру из успешного исполнения эталона: он должен соответствовать структурированным ожиданиям автора. Пустой или неуспешный эталон блокирует публикацию. В SQL-WRITE/DDL Check ученика referenceStatements повторно не исполняются на его среде.

## 5. Надёжность, версии и API

### 5.1. Доставка результата

Выбран durable transactional outbox в БД app. Check terminal result и eventId/checkId сохраняются атомарно. Outbox worker повторно доставляет только kernel DTO в courses progress projector; progress table хранит applied checkId/уникальный inbox marker. Дубли не увеличивают счётчики. Подтверждённый passed не теряется при crash между сохранением Check и обновлением progress. Пока projection pending, UI показывает «Проверка пройдена, обновляем прогресс» и делает ограниченный poll, а не неверное решение.

Единым владельцем ActivityCheck, включая quiz, является labs-модуль. Его quiz grader работает внутри app без runner и sandbox уже на этапе 2. Lab flags ограничивают только REST/SQL; quiz зависит от общего features.interactive-lessons-enabled. Так courses получает все результаты через один completion DTO и не зависит от labs; существующий assessment не меняется. Наличие labs-модуля в build не требует включённого runtime.

Публикационный orchestration принадлежит admin (facades courses/content/labs). Допустимы зависимости admin → courses/content/labs/identity; labs → courses/content/identity; courses → content/identity; content → identity/kernel. Completion event DTO в shared kernel; courses не импортирует labs entity/repository. Ни app controller, ни frontend не пишут чужой progress напрямую. В app runtime явно подключить courses/content/labs, а не оставить их только testImplementation.

### 5.2. Idempotency и версии

После удаления raw operation оставлять key/hash/context/status/summary tombstone до удаления account/run по политике. Повтор старого ключа никогда не исполняется заново: вернуть существующий ID/summary; raw detail endpoint может дать 410 operation_details_expired. После удаления аккаунта доступ к ключу отсутствует. Event/outbox references сохраняются, пока не подтверждена projection. Tombstones также входят в quota/retention расчёт ёмкости основной БД.

Course expectedVersion повышается от его draft children и замены Activity/Fixture references, но не от редактирования независимой library draft. Activity, Fixture, ContentIssue, LearningDraft имеют собственные versions; routes не требуют случайную версию не связанного курса. Asset ready immutable по bytes/checksum; смена media создаёт новый assetId. Preflight cache включает digest эталона/fixture/checker/policy compatibility и проверяемые asset checksums.

### 5.3. Дополнение маршрутов

| Метод и маршрут | Результат |
|---|---|
| GET `/api/admin/courses/{id}/preflights/{preflightId}` | queued/running/passed/failed + fieldErrors, snapshot hash/version; только staff с доступом к курсу |
| GET `/api/admin/courses/{id}/releases` | История релизов и immutable manifest, без выдачи student credentials |
| GET `/api/admin/previews/{previewId}/checks/{checkId}` | Авторский результат в своём preview; REVIEWER — только sanitized read-view, без private эталонов |
| POST `/api/admin/courses/{id}/clone` | Независимый draft с новыми course/module/lesson/placement IDs; shared Activity refs только по явному варианту clone mode |
| POST `/api/admin/courses/{id}/lessons/{lessonId}/clone` | Копия урока с новой identity и указанным целевым модулем/позицией |

Операции activity/fixture copy создают новый library id через POST с sourceRevisionId и copy=true; имя/версия контекста проверяются сервером. Асинхронная публикация возвращает preflight/statusUrl, а создание релиза после passed выполняется явной командой с expectedDraftVersion; не hidden автопубликацией.

## 6. Развёртывание и конфиг

Канонический глобальный флаг: features.interactive-lessons-enabled. Он запрещает новые enrollment и новые quiz/lab checks/execute при false, сохраняя чтение/историю/черновики текущих run. Staff CRUD остаётся доступным, labs preview/preflight execute дополнительно проверяют labs-флаги. labs.enabled — общий admission labs, labs.rest-enabled/sql-enabled — виды; emergency-stop.stop-active управляет остановкой принятых работ отдельно.

Production V1 — один VPS с основным app/PG и отдельным postgres-labs. Main app не получает Docker socket; только ограниченный provisioner/control process управляет фиксированным учебным контейнером и REST sandbox images. Обычный SQL start/reset создаёт/удаляет schema и роли, а не контейнер. Изолированный Java 21 runtime-подпроект содержит executor/supervisor/provisioner/http-target/parser; supervisor работает отдельно от исполняемого SQL/parser/HTTP-handler, но все процессы укладываются в общий бюджет VPS. Адреса, certificates, secrets и фиксированные image digests — deploy env/config. От автора не принимаются shell/Docker arguments.

Для изолированного HTTP-executor на старте JVM задать jdk.httpclient.disableRetryConnect=true, jdk.httpclient.enableAllMethodRetry=false и jdk.httpclient.redirects.retrylimit=1, builder.followRedirects(NEVER). Не устанавливать Authenticator: учебный Basic header формируется заранее из credentialRef без challenge retry. Не подключать cookie store/proxy окружения; только системно зарегистрированный gateway. Эти параметры документированы в [JDK 21 java.net.http](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/module-summary.html); контрактный fault-test считает фактические upstream-вызовы, потому что один вызов send ещё не доказывает отсутствие retry внутри клиента.

Начальные лимиты postgres-labs: memory 768 MiB, CPU 0.75, PID 128, PGDATA/WAL/temp tmpfs 256 MiB, /tmp 16 MiB, shared memory 32 MiB; max_connections 12, shared_buffers 64 MiB, work_mem 1 MiB, temp_file_limit 16 MiB, parallel query workers 0. Это общий бюджет, не умножение на число sessions. Логические SQL slots: 8 learner/preview + 1 checker/preflight; running 1 learner + 1 checker. REST сохраняет sandbox на session и отдельные limits из контрактов. Память main app/PG, runtime/parser/watchdog/REST учитывается дополнительно; startup отказывает при невозможном суммарном бюджете. До capacity report эти числа не являются обещанием количества пользователей.

Периметр реализовать в существующем production nginx перед app (см. deploy/FIRST-RELEASE.md и RELEASES.md): штатные [limit_req](https://nginx.org/en/docs/http/ngx_http_limit_req_module.html)/[limit_conn](https://nginx.org/en/docs/http/ngx_http_limit_conn_module.html), body size и header/idle timeouts. Дополнительный Caddy/NGINX chain не обязателен; Caddy из deploy/docker-compose.yml — альтернативный пример. Прямой публичный app:8080 не допускается; для dev — loopback. Доверять client IP только от известных proxy hops, не пользовательскому заголовку. Системные firewall/edge лимиты дополняют эти модули.

Важно: [client_body_timeout NGINX](https://nginx.org/en/docs/http/ngx_http_core_module.html#client_body_timeout) измеряет промежуток между чтениями, а не полное время загрузки. Для upload buffering отключён, app streaming handler контролирует полный body deadline 300s и прекращение входного потока; JSON/body — отдельный короткий total deadline. Нельзя объявить slow-stream закрытым только через idle timeout. Учебное исполнение начинается после завершения upload/validation и имеет свой независимый execution deadline.

## 7. Стартовый backlog и условия готовности

Промпт нового чата: [реализация интерактивных уроков](interactive-lessons-implementation-prompt.md).

Порядок исполнения остаётся §16 основной спеки. Первая реализационная задача: подключить runtime courses/content в app, ввести DTO/schema и миграции draft/program/document/activity, затем server CRUD и один вертикальный read-only урок с опубликованным релизом. Следом тесты/progress/outbox, затем labs. Создание новых SQL/runner контейнеров не требуется для этапа текстового редактора.

До включения настоящего REST/SQL обязательны: Linux Docker runtime на том же VPS/CI, ограниченный provisioner/watchdog, SQL schemas/roles/fixtures, AST corpus, cancel/terminate/shared-stop tests, закрытые сети, memory/storage budgets и deployment preflight. Это задачи реализации с фиксированным решением. Отдельный lab-host не нужен.

При первоначальной проверке 2026-11-28 Node/Java 21 были доступны, Docker CLI установлен, daemon dockerDesktopLinuxEngine не запущен; это историческое наблюдение, в новом чате проверить заново. Docker-интеграции новой функции не объявляются пройденными. Для этапов labs нужен работающий local/CI daemon; для этапа 1 это не блокер. В V1 требуется env адреса postgres-labs на том же VPS, а не покупка отдельного lab-host.

## 8. Контрольный список Definition of Ready

- [x] Основная цель, четыре вида уроков и структура админки/портала описаны и связаны с макетами.
- [x] Scope V1 и отложенные OAuth/брокеры/биллинг перечислены явно.
- [x] Роли, public/private DTO, версии и поведение при правках зафиксированы.
- [x] Шаблон REST, SQL capabilities, проверки и ошибки имеют определённое поведение.
- [x] Queue/epoch/cutoff/idempotency/outbox не оставляют известного окна ложного зачёта или replay записи.
- [x] Изоляция, storage, периметр, watchdog и hard-stop имеют выбранную схему реализации.
- [x] Продуктовые/архитектурные развилки из предыдущего review закрыты решениями RD-01–RD-15.
- [x] Приёмка и последовательность этапов доступны разработчику; runtime/deploy проверки не выдаются за уже выполненные.

**Открытые вопросы, требующие решения пользователя до начала этапа 1: отсутствуют.** Это не обещание отсутствия будущих дефектов. Обнаруженное при реализации противоречие фиксируется как изменение baseline с воспроизводимым тестом; уже существующие ограничения не обходятся ради зелёного happy path.

## 9. Проверки документов и исходного проекта

| Проверка | Результат и предел вывода |
|---|---|
| Backend Gradle build через Java wrapper | BUILD SUCCESSFUL; текущий проект собирается, существующие backend-тесты проходят. Модули content/courses пока NO-SOURCE; это не проверка будущей функции |
| node --test analystgym/tasks-mockup/tests/*.test.cjs | 39 passed, 0 failed; регрессия текущего портала, не интеграция новых labs |
| node analystgym/admin-mockup/build.mjs | 24 HTML-экрана; сборка и JS syntax корректны. Не заменяет ручной UX-проход |
| Статическая проверка baseline 1.2 и handoff | 11 файлов, 48 локальных ссылок, 3 якоря, 5 JSON-примеров; ошибок ссылок/JSON/UTF-8/fences/whitespace нет. AC-01–AC-28 уникальны и расположены одной таблицей |
| Общий YAML-профиль baseline 1.2 | SnakeYAML 2.3, duplicate keys запрещены: shared-postgres, analystgym_labs, instance memory/data 768/256 MiB, 8+1 schema contexts, 1+1 reserved execution slots, flags false; прежних SQL per-workspace memory/storage keys нет |
| git diff --check для docs | Ошибок пробелов нет; Git предупреждает об обычной нормализации LF/CRLF |
| Docker runtime / новые security integrations | Daemon не запущен; не выполнялись и не объявляются пройденными. Обязательны перед включением REST/SQL |

В рамках проверки изменены только документы функции и ссылки из anchor-документов. Runtime, production compose, конфиги деплоя и код publisher/viewer не менялись. Описанные новые edge limits, SQL runtime и parser остаются проектными требованиями до реализации и runtime-проверки.
