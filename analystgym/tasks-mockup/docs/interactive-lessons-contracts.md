# Интерактивные уроки — данные и контракты V1

Версия 1.2, 2026-11-28. Нормативное приложение к [функциональной спецификации](interactive-lessons-spec.md). Это проект контрактов, готовый к поэтапной реализации, не описание существующего API. В реализации потребуются JSON Schema/DTO и OpenAPI, проверенные тестами на приведённых примерах. Точная поверхность SQL/REST и решения RD-01–RD-15: [проверка готовности baseline 1.2](interactive-lessons-readiness.md).

Обязательные гарантии остановки и периметра: [профиль защиты](interactive-lessons-protection.md). Долгое ожидание браузера нельзя прекратить без учёта того, что работа на сервере могла продолжиться.

## 1. Общие правила

- ID сущностей — UUID; slug — изменяемый человекочитаемый адрес. Revision ID — отдельный UUID, не optimistic version. `schemaVersion=1` относится к формату документа.
- `version` — неотрицательный integer для optimistic locking. Метаданные, программа, дочерние документы и замена ссылок в course draft атомарно увеличивают course draft version. Независимые Activity/Fixture drafts имеют собственную version и не изменяют курс до явной замены pinned reference. Порядок — полный упорядоченный массив ID, без повторов и пропусков.
- Время — UTC ISO-8601, SQL-date — `YYYY-MM-DD`. Десятичные SQL-числа передаются строками с типом, не через JS floating point. Binary — asset/file reference, не base64 в обычном JSON урока.
- Публичный и авторский DTO — разные типы с allowlist сериализацией. Нельзя вернуть одну JPA-сущность и лишь скрыть поля в браузере.
- Команды create/publish/session/execute/check/reset используют `Idempotency-Key` (UUID), ключ связан с owner, endpoint, сущностью и canonical body hash. Повтор с тем же body возвращает прежний outcome; иной body — 409.
- Удаление raw history не удаляет key/hash/context/outcome tombstone. Старый ключ возвращает прежний ID/summary без нового side effect; детали могут быть недоступны с 410 operation_details_expired. Tombstone хранится до удаления контекста/аккаунта, учитывается в общей ёмкости БД.
- Сначала проверяются текущие права, затем возвращается idempotency-результат. Совпадение ключа не обходит отзыв доступа. Токены/пароли из тела не попадают в логи, canonical idempotency payload содержит credentialRef вместо значения секрета.
- Неизвестные поля, несовместимые типы и неподдерживаемая версия отвергаются с fieldErrors. Сервер не подменяет опечатку default-значением и не принимает resourceRef/DSN/timeout из документа автора.
- Публичная пагинация имеет max pageSize из конфига. Сервер сам считает progress. CORS платформы не открывается произвольному origin для исполнения labs.

## 2. Сущности и ограничения

| Сущность | Ключевые поля/инварианты |
|---|---|
| `Course` | id, slug, draftVersion, title, description, audience, outcomes, currentReleaseId, status; метаданные draft отделены от release |
| `Module` / `Lesson` | stable id, courseId; позиции — в draft-программе; урок принадлежит одному модулю одного курса |
| `LessonDocumentRevision` | id, lessonId, schemaVersion, blocks JSONB; immutable после включения в release |
| `Placement` | stable id внутри lesson, type, section, order; content либо activityRevisionId; required только для quiz/lab |
| `ActivityRevision` | activityId, revisionId, kind quiz/rest/sql, authorConfig, privateCheckConfig; ссылки на exact fixture revision и templateVersion |
| `FixtureRevision` | id, activity kind, validated structure/data/assets; никто не правит опубликованную редакцию in place |
| `Asset` | id, owner/context, MIME, size, checksum, storageKey, state staged/ready/failed; storageKey приватен |
| `CourseRelease` | id, courseId, number, manifest, createdBy, publishedAt, available/withdrawn; manifest не содержит mutable latest refs |
| `ReleaseWaiver` | releaseId + placementId, reason, actor, timestamp; только снятие обязательности, отдельный audit |
| `EnrollmentRun` | id, userId, courseId, releaseId, sequence, startedAt; добровольный повтор создаёт sequence+1 |
| `LearningDraft` | runId + lessonRevisionId + placementId, version, payload, updatedAt; секретных полей auth нет |
| `PlacementProgress` | runId + placementId, status, firstPassedAt, lastCheckId; passed монотонен для run |
| `LabSession` | id, owner, purpose, run/preview context, placementId, activityRevisionId, epoch, status/version/TTL; для SQL — trusted schema/role refs и resourceEpoch, не клиентский input |
| `LabOperation` | id, sessionId, session epoch, SQL resourceEpoch, kind, owner, command hash/snapshot, lease/deadline/status/result; context immutable |
| `ActivityCheck` | id, owner/context, activity/checker/fixture versions, epoch, cutoff, submitted payload, terminal outcome, feedback |
| `CompletionOutbox` / `ProgressInbox` | terminal Check + completion event атомарны; повторная доставка по checkId не меняет результат дважды; courses не импортирует labs entity |
| `SqlResourceState` | один postgres-labs: resourceEpoch, health/admission, container incarnation; registry schema/role/backend identities и cleanup leases хранятся в основной БД, не только в эфемерном учебном PG |
| `ContentIssue` | reporterId, release/lesson/placement/revision/check refs, message, optional explicitly attached solution, new/resolved, resolution; credentials не прикладываются |

Нужны FK/уникальные индексы на контекст активной session, operation key, draft/progress context. Удаление draft не каскадит опубликованный manifest и попытки. Не менять существующие practice.attempts/assessment ради имитации совместимости.

ActivityCheck (quiz/rest/sql) принадлежит labs-модулю. Quiz grader работает в app без runner/sandbox и не зависит от labs.enabled; общий features.interactive-lessons-enabled всё равно применяется. Completion всех видов доставляется в courses через один outbox-контракт.

## 3. Документ урока

Пример PUT документа: expectedVersion относится к агрегату draft курса, а document — к редактируемому содержанию. GET возвращает version отдельно от document. Тест расположен в лекции: это один placement, его вкладка «Тесты» лишь ссылается на него.

```json
{
  "expectedVersion": 7,
  "document": {
    "schemaVersion": 1,
    "lessonId": "00000000-0000-4000-8000-000000000001",
    "blocks": [
    {
      "id": "10000000-0000-4000-8000-000000000001",
      "type": "text",
      "section": "lecture",
      "content": {"format": "markdown", "source": "## От запроса к результату\nРазберём пример."}
    },
    {
      "id": "10000000-0000-4000-8000-000000000002",
      "type": "quiz",
      "section": "lecture",
      "required": true,
      "activityRevisionId": "20000000-0000-4000-8000-000000000001"
    }
    ]
  }
}
```

Порядок определяется массивом; отдельное поле order в этом DTO не нужно. На сервере index может храниться отдельно. Content для table — массив columns/rows, image — assetId/alt/caption, video — assetId/posterAssetId/transcript/captionsAssetId, material — assetId либо validated httpsUrl. Для activity запрещён одновременно content с дублирующим условием.

Ссылки из другого курса должны быть авторизованы как библиотечные Activity/Asset; подмена revision UUID не открывает неразрешённый draft. Guest preview DTO компилируется из release, не из текущих draft-ссылок.

## 4. Авторские Activity

### 4.1. Quiz

`title`, `instructions`, `passingPercent`, `questions[] {id, type single|multiple, prompt, options[] {id,text}, correctOptionIds[], explanation}`. ID вопросов/вариантов сохраняются при перестановке. Минимум 1 вопрос, 2 варианта, 1 правильный ответ; верхние лимиты в конфиге. Ответы ученика — questionId + множество optionIds, без клиентского score.

Публичный ActivityView содержит только title/instructions/questions с id/type/prompt/options и passingPercent. CorrectOptionIds/explanation выдаются в feedback после Check, а не при GET документа. Порядок вариантов в V1 фиксирован; случайное перемешивание и экзаменационный режим не подразумеваются.

### 4.2. REST

```json
{
  "kind": "rest",
  "title": "Повторное создание заявки",
  "instructions": "Создайте заявку и повторите тот же запрос с тем же ключом.",
  "template": {"id": "applications", "version": 1},
  "fixtureRevisionId": "30000000-0000-4000-8000-000000000001",
  "trainingAuth": "bearer",
  "starter": {
    "method": "POST",
    "pathTemplate": "/applications",
    "pathParameters": [],
    "query": [],
    "headers": [{"name": "Idempotency-Key", "value": "application-001", "enabled": true}],
    "body": {"mode": "raw", "mediaType": "application/json", "text": "{\"client\":\"Анна\",\"product\":\"GYM\"}"}
  },
  "editable": ["headers", "body", "auth"],
  "steps": [
    {"id": "create", "instruction": "Создайте заявку"},
    {"id": "repeat", "instruction": "Повторите запрос"}
  ],
  "hints": ["Повторите тело и ключ без изменения."],
  "referenceActions": [
    {"stepId": "create", "requestSource": "starter", "authSource": "session.write"},
    {"stepId": "repeat", "requestSource": "starter", "authSource": "session.write"}
  ],
  "checks": {
    "kind": "rest_state",
    "rules": [
      {"type": "intentional_calls", "method": "POST", "path": "/applications", "minimum": 2},
      {"type": "same_idempotency_pair"},
      {"type": "created_resources", "count": 1}
    ]
  }
}
```

Любое правило `checks.rules[]` может содержать `message` (до 300 символов): фразу для
ученика, что должно получиться. Она приходит в `feedback[].message` после проверки;
без неё сервер отдаёт общую подсказку по виду правила. Клиент показывает первое
невыполненное условие в порядке правил, остальные сворачивает.

Это авторский DTO; checks и эталонные действия хранятся закрыто. Публично выдаются шаги/условие/starter/доступные capabilities; поля, не помеченные editable, фиксируются и сервером. Пользовательские значения могут быть ошибочными для учебного API, но не нарушать platform boundary.

referenceActions содержит request либо requestSource=starter (взаимоисключающие варианты), authSource и необязательные структурированные bindings. Это конечный эталон для автоматического preflight, не программа ученика. REST fixture, правила selectors/bindings и allowlist проверок определены в baseline 1.2 §3.1. Для SQL data_change/create_table используется checks.referenceStatements[] (§4 baseline); query сохраняет checks.referenceSql. Верхний лимит — 10 эталонных действий, заданный сервером.

`trainingAuth` задаёт, что требует учебный endpoint; `request.auth.mode` — что предъявляет ученик. Учебный отказ возникает при несоответствии. Полученные credentials учебной session доступны через отдельный owner-only endpoint и не включаются в starter. Новые registered templates добавляются кодом/доверенным пакетом, не JSON-скриптом автора.

Authorization, X-API-Key и cookies не вводятся в сохраняемый raw headers-массив: ими управляет auth-панель через credentialRef. Иначе автосохранение произвольного заголовка сохранило бы секрет как обычный текст. Сформированное учебное представление запроса показывает название/схему заголовка, значение по умолчанию маскируется. Нельзя одновременно передать два источника auth; сервер отвергает конфликт, а не выбирает случайный.

Каждый `steps[]` может задавать открытые `title`, `starter`, `editable` и
`authorization` (`none`, `read`, `write`). Это подготовленные запросы ученика,
не закрытые `referenceActions`. Необязательный `fixedRows` (`query`, `headers`) в
Activity или шаге запрещает добавлять, убирать и переименовывать строки раздела:
меняются только значения. Пустой раздел скрыт. Значение шага заменяет общее,
без поля действует прежнее поведение; состав строк проверяет и сервер.
Необязательный `bodyModes` (непустой список из `none`, `raw`, `binary`, `multipart`) в
Activity или шаге ограничивает форматы тела, доступные ученику. Один формат показан
без списка, единственный `none` скрывает раздел тела. Значение шага заменяет общее,
без поля доступны все форматы. Формат подготовленного запроса обязан входить в список;
команду с другим форматом сервер отклоняет. HTTP-команда по-прежнему передаёт stepId автоматически.
GET/PUT ученического `/draft?stepId=...` сохраняет независимую версию запроса;
stepId проверяется по закреплённой редакции и должен совпадать с payload.stepId.
Без query-параметра сохраняется совместимость прежнего черновика. Запросы одной
Activity используют общую session/epoch, а зачёт проверяет их общий журнал.
Черновик проверяется по структуре и размеру, допускает пустой/незавершённый path,
mediaType и ссылку файла. Данные auth и чувствительные заголовки не сохраняются.
Полная проверка маршрута, закреплённых полей и тела остаётся на execute, поэтому
сохранение незавершённой формы не разрешает исполнить некорректный запрос.

Учебный `applications@1` также принимает `POST /token` с raw-телом
`application/json` (объект со строковыми полями) или `application/x-www-form-urlencoded`: `grant_type=client_credentials`,
`client_id=demo-client`, `client_secret=demo-secret`, необязательный `scope=read`
или `read write`. Это публичные реквизиты учебного клиента, не credentials платформы.
Endpoint выдаёт настоящий `access_token` текущей среды, `token_type=Bearer` и `scope`;
ответы запрещено кешировать. Ошибки формы/клиента/grant/scope: 400 с `error` и
`error_description`; неподдерживаемый media type — 415, метод — 405.
Endpoint доступен в bearer-средах и требует ту же подписанную operation context.
`access_token` возвращается ученику без маски и хранится в результате операции до обычной очистки
сырых ответов (`labs.retention.raw-operation-hours`). Он случайный, действует только в этой среде и умирает
вместе с ней; шлюз без подписи его не принимает. Следующий запрос предъявляет токен через
`session.read` / `session.write` ссылку, значение не попадает в черновики.
После успешного `/token` UI получает owner-only ссылки и автоматически выбирает Bearer.
Полный OAuth authorization server (redirect/consent/code/refresh) не является частью этого grant.
Неизвестный относительный путь, включая Unicode, доходит до API и возвращает HTTP 404.
Шлюз и supervisor запрещают внешние URL, query/fragment в поле пути, обход каталогов
и служебные сегменты `_control`; учебная авторизация защищённых ресурсов сохраняется.

### 4.3. SQL

```json
{
  "kind": "sql",
  "title": "Новые заявки клиентов",
  "instructions": "Верните id и client новых заявок, по возрастанию id.",
  "fixtureRevisionId": "30000000-0000-4000-8000-000000000002",
  "capability": "query",
  "starter": {"sql": "SELECT\nFROM applications;"},
  "guided": {"enabled": true, "sample": "SELECT id, client FROM applications WHERE status = 'NEW' ORDER BY id;"},
  "hints": ["Фильтрация строк задаётся через WHERE."],
  "checks": {
    "kind": "sql_result",
    "referenceSql": "SELECT id, client FROM applications WHERE status = 'NEW' ORDER BY id;",
    "columns": [{"name": "id", "type": "integer"}, {"name": "client", "type": "text"}],
    "ordered": true,
    "requireColumnNames": true,
    "requiredConstructs": [],
    "extraFixtureRevisionIds": []
  }
}
```

`capability`: query, data_change или create_table. Сервер сопоставляет её с системным profile; автор не передаёт имя произвольной policy. Для data_change checks задают целевые таблицы/affected set, baseline invariants, разрешённый вид statement и ожидаемое состояние. Для create_table — allowed table names и expected columns/constraints. Любой checker использует код из поддерживаемого набора, без исполняемого кода автора.

`requireColumnNames` по умолчанию false. В примере true, поскольку условие явно задаёт имена столбцов. Изменение aliases и форматирования само по себе не ошибка решения.

Пример SQL-фикстуры: таблица applications с id INTEGER PK, client TEXT NOT NULL, status TEXT NOT NULL; строки 101/Анна/NEW, 102/Максим/APPROVED, 103/Дина/NEW. Вариант DELETE дополнительно указывает target id=102, а 101/103 — контрольные. Фикстура CREATE TABLE содержит только исходные зависимости; сама создаваемая таблица отсутствует.

Expected result получают из referenceSql на чистых данных при preflight и проверяют schema/лимиты. Для DML/DDL эталон выполняется отдельно, результат сериализуется типизированно. Если эталон не укладывается в quota или зависит от незаявленного nondeterminism, публикация блокируется. Часы и locale fixtures задаются template/profile, не системным временем автора.

Закрытые `checks.kind=sql_state` и `sql_schema`, набор `requiredConstructs`, типизированные changes/ожидаемая структура определены в [baseline 1.2 §4](interactive-lessons-readiness.md#4-точные-виды-закрытых-sql-проверок). Для DML у всех изменяемых таблиц обязателен PK; контроль сохранности остальных строк включён. SQL grammar/functions/parser-helper и exact REST applications@1 contract заданы там же в §2–3 и обязательны для DTO/schema, UI и runner.

## 5. API автора

Все маршруты `/api/admin/...` ниже доступны METHODIST/SUPERADMIN, кроме явно отмеченных read-only preview для REVIEWER. Все мутации проверяют актуальную роль и CSRF; optimistic version относится к изменяемому aggregate: course draft для программы/документов, собственная version для Activity/Fixture/ContentIssue. Создание несуществующей сущности не требует фиктивной версии.

| Метод и маршрут | Назначение |
|---|---|
| GET/POST `/api/admin/courses` | Список и создание draft |
| POST `/api/admin/courses/{id}/clone` | Копия draft с новыми course/module/lesson/placement IDs; Activity refs — только по явному clone mode |
| GET/PUT `/api/admin/courses/{courseId}/draft` | Метаданные и программа; PUT с expectedVersion |
| POST `/api/admin/courses/{courseId}/modules` | Добавить модуль в заданное место |
| PUT/DELETE `/api/admin/courses/{courseId}/modules/{moduleId}` | Настройки / удаление из draft с подтверждённым списком уроков |
| POST `/api/admin/courses/{courseId}/lessons` | Создать урок, указать moduleId и позицию |
| PUT/DELETE `/api/admin/courses/{courseId}/lessons/{lessonId}` | Метаданные / убрать из нового draft |
| POST `/api/admin/courses/{id}/lessons/{lessonId}/clone` | Копия с новой identity, целевым moduleId и позицией |
| PUT `/api/admin/courses/{courseId}/order` | Полный массив modules с ordered lessonIds; атомарная валидация принадлежности |
| GET/PUT `/api/admin/courses/{courseId}/lessons/{lessonId}/document` | Author document; PUT с expectedVersion курса |
| GET/POST `/api/admin/activities` | Библиотека и создание Activity draft |
| GET/PUT `/api/admin/activities/{id}/draft` | AuthorConfig/checks; собственный expectedVersion Activity |
| POST `/api/admin/activities/{id}/revisions` | Зафиксировать валидированную редакцию Activity, не публиковать курс |
| GET/POST `/api/admin/fixtures` | Выбор/создание структурированных фикстур |
| GET/PUT `/api/admin/fixtures/{id}/draft` | Структура и строки, собственная version |
| POST `/api/admin/fixtures/{id}/revisions` | Валидация/фиксация immutable revision |
| POST `/api/admin/courses/{id}/preflights` | 202 + preflightId/statusUrl; проверка snapshot aggregate version |
| GET `/api/admin/courses/{id}/preflights/{preflightId}` | queued/running/passed/failed, fieldErrors, snapshot hash/version |
| POST `/api/admin/courses/{id}/releases` | Публикация expectedDraftVersion с успешным preflight того же snapshot/hash |
| GET `/api/admin/courses/{id}/releases` | История релизов и immutable manifest, без student credentials |
| POST `/api/admin/courses/{id}/archive` | Убрать курс с витрины, сохранив доступ начавших |
| POST `/api/admin/releases/{id}/withdraw` | Запретить доступ/исполнение конкретного релиза, reason обязателен |
| POST `/api/admin/releases/{id}/waivers` | placementId + reason; снять обязательность, аудит |
| POST `/api/admin/previews` | Создать pinned draft-snapshot preview с независимыми средами |
| GET `/api/admin/previews/{id}` | Preview без скрытой части для проверки отображения; owner/staff access, REVIEWER read-only |
| POST `/api/admin/previews/{id}/blocks/{placementId}/lab-sessions` | Авторский запуск через тот же labs service |
| POST `/api/admin/previews/{id}/blocks/{placementId}/checks` | Проверить на snapshot; не обновляет learner progress |
| GET `/api/admin/previews/{previewId}/checks/{checkId}` | Результат в своём preview; REVIEWER — sanitized read-view без private эталона |
| GET `/api/admin/content-issues` | Сообщения о проблемах содержания, без неподелённых личных попыток |
| PUT `/api/admin/content-issues/{id}` | resolved + resolution, optimistic version |

Create/clone возвращает 201 + id/version; сохранение — 200 + новая version; delete draft — 204. Вызовы author preview после изменения черновика остаются на snapshot; «Обновить preview» создаёт новый context, не меняет старые запуски. Preview других авторов без прав доступа к контенту не выдаёт private checks.

Activity/Fixture copy создаётся через POST коллекции с sourceRevisionId и copy=true. Preflight только проверяет: после passed нужен отдельный POST releases, автоматической публикации нет. Ready asset immutable по bytes/checksum; замена файла создаёт новый assetId.

Публикация использует transactional compare-and-set и immutable snapshot hash. Если за время проверки изменилось содержимое, asset, fixture или activity reference, новый preflight обязателен. Недоступность runner не позволяет обойти обязательный прогон кнопкой «всё равно опубликовать».

## 6. API ученика и медиа

| Метод и маршрут | Назначение |
|---|---|
| GET `/api/courses` | Публичный каталог только available releases |
| GET `/api/courses/{id}` | Overview, current releaseId, программа и правила доступа; без закрытых уроков/ответов |
| GET `/api/courses/{id}/preview-lessons/{lessonId}` | Только опубликованный preview-document; без checks и lab credentials |
| POST `/api/courses/{id}/enrollments` | Начать текущий релиз; возвращает имеющийся активный run или создаёт его |
| POST `/api/learning/runs/{id}/repeat` | Явное новое прохождение текущего релиза; старое сохраняется |
| GET `/api/learning/runs/{id}` | Pinned программа, progress и resume pointer владельца |
| GET `/api/learning/runs/{id}/lessons/{lessonId}` | Публичный learner document + текущие статусы владельца |
| PUT `/api/learning/runs/{id}/lessons/{lessonId}/read` | readAcknowledged true/false; зачёт обязательных заданий считает сервер |
| GET/PUT `/api/learning/runs/{id}/blocks/{placementId}/draft` | Черновик без secret values, expectedVersion |
| POST `/api/learning/runs/{id}/blocks/{placementId}/lab-sessions` | Start/resume своей session; revision/ресурс определяет сервер |
| POST `/api/learning/runs/{id}/blocks/{placementId}/checks` | Quiz answer set либо immutable lab snapshot/operation references |
| POST `/api/learning/runs/{id}/blocks/{placementId}/issues` | Сообщить о проблеме; ограниченный текст, optional shareSolution |
| GET `/api/learning/runs/{id}/blocks/{placementId}/checks` | История checks владельца, pagination |
| GET `/api/labs/sessions/{id}` | Статус, epoch, capabilities, TTL, credential availability |
| GET `/api/labs/sessions` | Только свои активные session, имя упражнения и deadline; для освобождения личного лимита |
| POST `/api/labs/sessions/{id}/operations` | HTTP/SQL-команда, expectedEpoch, stepId, operation key |
| GET `/api/labs/operations/{id}` | Статус и sanitized результат владельца |
| POST `/api/labs/operations/{id}/cancel` | Запрос отмены; не обещает отмену уже совершённого side effect |
| POST `/api/labs/sessions/{id}/reset` | expectedEpoch; 202 до безопасного завершения reset |
| POST `/api/labs/sessions/{id}/close` | Остановить/очистить сессию, сохранить историю |
| GET `/api/labs/sessions/{id}/credentials` | Только REST training credentials владельца, no-store; SQL DSN/role/password не выдаются, для SQL — operation_not_supported |
| POST `/api/labs/sessions/{id}/credential-inputs` | Только REST: credentials по TLS, encrypted ephemeral storage, opaque credentialRef; SQL connection credentials клиент не задаёт |
| GET `/api/learning/checks/{id}` | Polling результата проверки владельца |
| POST `/api/assets/uploads` | Streaming multipart upload; purpose author_content/lab_attachment, role/context и квота |
| GET `/api/assets/{id}/status` | Результат server validation |
| GET `/api/assets/{id}/content` | Проверка доступа, Range для видео, safe headers, без публичного storageKey |

В read routes с owner data — no-store. GET credentials не продлевает TTL и также rate limited. Секретные поля не сохраняются в localStorage и не восстанавливаются между устройствами: UI показывает «Введите заново». Остальной черновик восстанавливается. Polling: первый вопрос через 150 мс, затем паузы растут до 2 секунд, всего около 30 секунд, с backoff при ошибках и остановкой на terminal outcome/hidden tab.

Для start repeat различать «продолжить» и «начать заново»: обычный enrollment POST не обнуляет run. Параллельные вкладки получают один активный run; repeat требует expectedRunVersion и idempotency key.

## 7. Примеры исполнения и результата

Команда REST — platform-session находится в cookie/CSRF, учебная auth внутри JSON:

```json
{
  "expectedEpoch": 2,
  "stepId": "repeat",
  "command": {
    "kind": "rest",
    "method": "POST",
    "path": "/applications",
    "query": [],
    "headers": [{"name": "Idempotency-Key", "value": "application-001", "enabled": true}],
    "auth": {"mode": "bearer", "credentialRef": "session-credential-opaque"},
    "body": {"mode": "raw", "mediaType": "application/json", "text": "{\"client\":\"Анна\",\"product\":\"GYM\"}"}
  }
}
```

Команда SQL: `{"expectedEpoch":2,"stepId":"query","command":{"kind":"sql","sql":"SELECT id, client FROM applications WHERE status = 'NEW' ORDER BY id;"}}`.

Команда не принимает activityRevisionId/ownerId/target host/policy из клиента. Runner получает их из проверенного server snapshot. Перед исполнением сервер проверяет editable, capabilities, тип body, размеры и ownership asset/credential refs. Пустые/неверные учебные credentials допустимы; подмена чужого credentialRef — platform error.

Принятие: HTTP 202, `{operationId, sessionId, epoch, status:'queued', statusUrl}`. REST 401 в результате не становится HTTP 401 платформенного endpoint:

```json
{
  "operationId": "40000000-0000-4000-8000-000000000001",
  "status": "succeeded",
  "epoch": 2,
  "result": {
    "kind": "rest",
    "httpStatus": 401,
    "headers": [{"name": "Content-Type", "value": "application/json"}],
    "body": {"mediaType": "application/json", "text": "{\"error\":\"invalid_token\"}"},
    "truncated": false
  }
}
```

SQL result: `columns[] {name,type}`, `rows[][]` (тип определяется column), `affectedRows`, `commandTag`, `truncated`. При SQL-ошибке `result.kind=sql_error`, `sqlState`, безопасное `message`, опциональный position; операция succeeded в смысле завершённого диалога с движком. При потере engine/runner — infrastructure failure. Binary HTTP result возвращает owner-bound downloadable asset reference с metadata, а не исполняемый HTML.

Check request для quiz: `{"answers":[{"questionId":"...","optionIds":["..."]}]}`. Для SQL-read: `{"sessionId":"...","expectedEpoch":2,"solution":{"sql":"..."}}`; этот SQL-снимок исполняется в чистой check-среде. Для REST/DML/DDL: `{"sessionId":"...","expectedEpoch":2,"throughOperationId":"..."}`; сервер под session row lock сравнивает cutoff с последней принятой операцией и ставит Check следующим barrier очереди. Старый cutoff — 409 operation_cutoff_conflict; чужой — 404. После предшествующих операций и до последующих снимается read-only state/journal snapshot одной epoch. SQL экспорт ограничен по типизированным rows/schema/bytes, без повторного выполнения изменяющего SQL.

До первой операции throughOperationId=null и lastAcceptedOperationId=null: Check исходного состояния допустим; критерии должны подтвердить цель, пустой журнал сам по себе не даёт passed. Check ID не становится operation cutoff и не скрывает новые принятые команды.

Check acceptance: 202 + checkId/statusUrl. Terminal result: `{outcome:passed|incorrect|technical_error, feedback:[{criterionId,state,message}], progress, versions}`. Feedback содержит только предназначенную ученику информацию. История содержит context/revisions/time и submitted solution; private fixture values и эталонные SQL не раскрываются. Статус HTTP 200/202 никак сам по себе не выдаёт passed.

Terminal Check и completion event сохраняются одной транзакцией. Durable outbox доставляет событие в courses, progress projector применяет его идемпотентно по checkId. До projection результат содержит progressStatus=pending; UI показывает «Проверка пройдена, обновляем прогресс», затем ограниченно опрашивает run. Для preview progressStatus=not_applicable. Crash/retry не теряет и не дублирует passed.

## 8. Ошибки и неизвестный исход

Формат platform error: `{error:{code,message,fieldErrors:[{path,message}],retryable,operationId?,traceId}}`. Внутренний stack trace, DSN, IP инфраструктуры и credentials отсутствуют.

| HTTP | code | Действие интерфейса |
|---|---|---|
| 400 | invalid_payload / unsupported_schema | Подсветить конкретное поле, сохранить форму |
| 401 | authentication_required | Вход в AnalystGYM с возвратом к placement |
| 403 | access_denied / csrf_invalid | Показать отказ; не повторять мутацию автоматически |
| 404 | not_found | Не раскрывать чужой объект и его существование |
| 409 | version_conflict / epoch_conflict / idempotency_conflict | Сохранить локальную копию, получить актуальный контекст; не перезаписывать |
| 409 | operation_cutoff_conflict | Получить последнюю операцию; явно проверить актуальное состояние, не подменять cutoff молча |
| 409 | session_recovery_required | Только inspect/recovery/reset, новая изменяющая команда не принимается |
| 409 | session_stopping | Остановка ещё не подтверждена; сохранить решение и ждать/читать статус, новый execute/check запрещён |
| 410 | session_expired / release_withdrawn | Предложить новую среду или доступную редакцию; история сохранена |
| 410 | operation_details_expired | Показать сохранённый outcome/summary; не повторять прежнюю запись |
| 413 | payload_too_large | Показать системный предел; не отправлять бесконечные повторы |
| 422 | content_invalid / operation_not_supported | Указать нарушенный контракт/публикационную ошибку |
| 429 | workspaces_busy | Все REST-места заняты активными учениками; показать message со сроком ожидания, запрос сохранён |
| 429 | rate_limited / capacity_exhausted | Retry-After, доступ к чтению; учебный результат не ухудшается |
| 429 | execution_cooldown / resource_budget_exhausted | Показать срок возобновления/бюджет; reset не обнуляет cumulative-квоту |
| 503 | capability_unavailable / runner_unavailable | Техническое состояние с повтором, не «решено неверно» |
| 503 | resource_circuit_open / supervision_unavailable | Новые работы не принимаются; health-probe выполняет система, не каждый клиент |

`outcome_unknown` возвращается как terminal operation state, а не как приглашение слепо повторить POST. Действия UI: посмотреть состояние учебной системы безопасной read-командой, сохранить решение, reset с подтверждением. Если безопасно сверить исход нельзя — только новая среда. Переподключение браузера сначала GET операции по своему ключу/ID.

## 9. Общий конфиг приложения

Ниже предлагаемые стартовые значения для разработки/пилота, не результаты нагрузочного теста и не настройки автора. Production включается только после проверки вмещаемости и реального enforcement на целевом хосте. Проверка бюджета учитывает обычные workspace и checker вместе.

```yaml
features:
  interactive-lessons-enabled: false
labs:
  enabled: false
  rest-enabled: false
  sql-enabled: false
  protection:
    watchdog-required: true
    watchdog-heartbeat-ms: 500
    stop-confirmation-budget-ms: 2000
    max-quarantined-workspaces: 2
    owner-execution-seconds-per-hour: 120
    global-execution-seconds-per-hour: 3600
    owner-operation-records-per-day: 1000
    global-operation-records-per-day: 20000
    global-raw-history-mib: 512
    max-log-bytes-per-operation: 65536
    container-log-max-mib: 5
    container-log-files: 2
    max-json-depth: 32
    automatic-http-attempts: 1
    follow-redirects: false
    repeated-exhaustion-count: 3
    repeated-exhaustion-window-seconds: 60
    owner-execution-cooldown-seconds: 60
    circuit-breaker:
      infrastructure-failures: 5
      window-seconds: 30
      open-seconds: 30
      half-open-probes: 1
    emergency-stop:
      rest: false
      sql: false
      stop-active: false
  sessions:
    idle-ttl-seconds: 600
    absolute-ttl-seconds: 1800
    per-user-live: 2
    provision-timeout-ms: 30000
    yield-after-seconds: 120
  admission:
    per-user-operations-per-minute: 20
    per-user-starts-per-minute: 3
    per-user-checks-per-minute: 30
    per-user-resets-per-minute: 2
    per-user-content-issues-per-day: 5
    per-user-polls-per-minute: 60  # в коде не реализован; при вводе пересчитать под частый старт polling
    sql-learning-workspaces: 8
    sql-check-workspaces: 1
    sql-running-learning-operations: 1
    sql-running-check-operations: 1
    rest-learning-workspaces: 8  # LABS_REST_SEATS
    rest-check-workspaces: 1
    running-operations: 2
    running-learning-operations: 1
    running-check-operations: 1
    max-queued: 20
    queue-timeout-ms: 15000
  rest:
    memory-per-workspace-mib: 128
    state-tmpfs-mib: 16
    cpu-per-workspace: 0.5
    pids-per-workspace: 64
    connect-timeout-ms: 1000
    execution-timeout-ms: 10000
    cancel-before-deadline-ms: 1000
    operation-deadline-ms: 25000
    max-request-bytes: 131072
    max-response-bytes: 1048576
    max-headers: 32
    max-query-parameters: 32
    max-file-bytes: 2097152
    max-multipart-parts: 8
    max-total-upload-bytes: 4194304
  sql:
    runtime-mode: shared-postgres
    database-name: analystgym_labs
    statement-timeout-ms: 2000
    lock-timeout-ms: 500
    execution-timeout-ms: 5000
    cancel-grace-ms: 1000
    operation-deadline-ms: 22000
    check-deadline-ms: 30000
    parser-timeout-ms: 500
    parser-max-heap-mib: 64
    instance:
      container-name: postgres-labs
      memory-mib: 768
      data-tmpfs-mib: 256
      tmpfs-temp-mib: 16
      shm-mib: 32
      cpu: 0.75
      pids: 128
      swap-enabled: false
      max-connections: 12
      shared-buffers-mib: 64
      work-mem-kib: 1024
      temp-file-limit-mib: 16
      max-wal-size-mib: 64
      min-wal-size-mib: 32
      max-parallel-workers-per-gather: 0
    workspace-storage-soft-limit-mib: 8
    max-fixture-bytes: 1048576
    max-tables: 4
    max-columns-per-table: 32
    max-user-indexes: 8
    max-query-bytes: 16384
    max-output-rows: 200
    max-check-rows: 1000
    max-output-bytes: 262144
    max-extra-fixtures: 2
    max-seed-rows: 1000
  retention:
    raw-operation-hours: 24
    check-details-days: 180
  resources:
    applications-v1:
      kind: http
      base-url: ${LAB_APPLICATIONS_URL}
      credential-secret-ref: LAB_APPLICATIONS_CONTROL_SECRET
    sql-v1:
      kind: shared-postgres
      runner-url: ${LAB_SQL_RUNNER_URL}
      credential-secret-ref: LAB_SQL_CONTROL_SECRET
```

Credentials этих resources — служебный контрольный канал; учебные Bearer/Basic/API key создаются отдельно на session+epoch. Ограничения IP/пользователя применяются совместно; показаны не все edge-level параметры reverse proxy. Значения могут уменьшаться и при старом pinned release; увеличение доступа автора к сети не происходит через смену document revision.

Периметр настраивается в reverse proxy/edge отдельно от YAML приложения и валидируется операционным preflight: simultaneous connections, rate/burst и deadlines headers/body обязательны. Стартовые профили пилота: headers 15s, body JSON 30s, streaming media upload 300s; это не продление execution deadline. Если выбранный gateway не поддерживает нужный контроль, нельзя считать параметр в app YAML реализацией периметра.

Cumulative execution-time/records бюджеты хранятся вне session и не сбрасываются reset/новой вкладкой. Перед работой резервируется полный execution budget, после завершения сверяется доверенное фактическое время; при unknown расходе резерв не обнуляется. Включены parser/checker/preview/preflight. В shared PostgreSQL это консервативный учёт execution wall time владельца, а не обещание измерить/ограничить весь его CPU/WAL отдельно от других; CPU hard cap и метрики действуют на instance. Cooldown ограничивает start/execute/check, сохраняя чтение/диагностику/отмену/cleanup. Учебные syntax/4xx/incorrect не считаются инфраструктурными failures.

Ограничение raw history действует также на записи/результаты операций в основной БД, не только на контейнерные логи. В пределах retention объём не растёт безлимитно: при достижении общего бюджета новые lab-start/execute/check отклоняются до очистки/освобождения, а уже подтверждённый progress не стирается. Параллельные записи резервируют байты атомарно; переполнение не допускается только потому, что каждая запись по отдельности меньше лимита.

`automatic-http-attempts: 1` означает отсутствие автоматического повторного upstream-вызова, включая retry HTTP-библиотеки. Повтор доставки platform-команды возвращает прежнюю operation; ученик повторяет запрос отдельным действием. Redirect выключен на уровне HTTP-клиента, а не только UI. Runtime сообщает в health, применён ли protection profile фактически; supervisory/quotas недоступны — новые дорогие работы fail closed.

`max-request-bytes` относится к JSON envelope и non-file raw-телу. В multipart/binary JSON содержит owner-scoped file refs; фактический поток файла ограничивают max-file/max-total-upload. В max-response-bytes входит decompressed body; large video/content assets имеют отдельную streaming-выдачу. Обычная команда не должна обходить размер raw-body, объявив его загруженным файлом: binary/multipart допустимы только для операций шаблона, разрешающих такие тела.

SQL mode shared-postgres обязателен в V1: один postgres-labs на том же VPS с database analystgym_labs; SQL workspaces в admission — schema/role contexts, не PG-контейнеры. PGDATA/WAL/query temp общего экземпляра находятся в size-limited tmpfs 256 MiB, отдельно /tmp 16 MiB и shared memory 32 MiB; rootfs read-only, swap контейнера выключен. Ограничения SQL instance и основного PG независимы. Объектный лимит проверяется AST/DDL и registry, TOAST/WAL учитываются storage cap. workspace-storage-soft-limit — accounting/admission threshold, не hard filesystem quota schema. max_wal_size — настройка checkpoints, не замена hard tmpfs limit; temp_file_limit не покрывает все данные таблиц. При отсутствии фактического enforcement sql-enabled не включается.

SQL instance memory 768 MiB включает tmpfs; лимит не умножается на sessions. Включать резерв main app/PG, runtime/parser/watchdog и REST при проверке общего VPS. OOM/storage exhaustion/shared restart могут прервать все SQL sessions: технический outcome/recovery с fencing resourceEpoch, без ухудшения ранее подтверждённого progress. max-check-rows ограничивает полный check result, max-output-rows — UI; эталон не обрезается незаметно.

Отдельный `content` config ограничивает размеры документа, число блоков/вопросов/вариантов и media uploads. Предлагаемые defaults: 100 blocks/lesson, 30 questions/quiz, 10 options/question, text block 64 KiB, image 5 MiB, attachment 10 MiB, video 200 MiB, staging TTL 24h. Большой video upload streaming, не byte[] в JVM; лимит HTTP обычной JSON-команды на него не распространяется. Все пределы валидируются и до сохранения, и при публикации.

Ученические attempts/progress сохраняются до удаления аккаунта; подробный payload проверки по истечении retention заменяется краткой записью outcome/versions/time. В UI виден срок доступности деталей. Raw lab credentials удаляются при reset/expiry, orphan files — уборщиком. Публичный asset нельзя удалить, пока он нужен доступному релизу.

## 10. Runner-протокол и гарантии

Внутренний канал аутентифицирован service credentials/TLS и не доступен браузеру. Worker получает из server-side job только фиксированные runner kind, template version, owner-scoped workspace, epoch, trusted policy snapshot, command/check snapshot и deadline. Никаких произвольных shell, image, DSN или mounts из клиентского JSON.

Команды внутреннего API: provision, execute, snapshot-check, cancel, reset, destroy, inspect. Все имеют jobId/session epoch/idempotency key и SQL resourceEpoch; inspect возвращает реальное состояние и идентификатор процесса/ресурса, не секреты. SQL student role не использует control credentials. Управляемый REST-стенд также поддерживает deadline/cancel/inspect по подписанному operation context, иначе прекращение HTTP-ожидания нельзя объявлять подтверждённой остановкой работы.

Операционный статус дополнительно содержит `stopReason`, `stopPhase` (none/requested/cancelling/killing/confirmed/unconfirmed), `stopConfirmed`, `startedAt`, `executionDeadlineAt`, `stopRequestedAt`, `stoppedAt`. `stoppedAt` задаётся только при подтверждении. Терминальный operation outcome_unknown может иметь stopConfirmed=false; тогда session/capacity остаются stopping/needs_recovery до control-plane reconciliation. Для завершённой записи timeout/cancel не обещает отмены side effect.

Контрольный процесс задаёт независимый deadline. SQL statement 2s → cancel/grace 1s → terminate конкретного backend с подтверждением; при неуспехе закрыть SQL admission и остановить весь postgres-labs в пределах hard execution budget 5s. Сигнал отмены не равен stopConfirmed; учитывать PID/backend start/session role/resourceEpoch. После общего stop affected sessions → needs_recovery, stale jobs/callbacks отклоняются, ресурс восстанавливается с resourceEpoch+1. Не освобождать capacity при unknown stop. REST: hard 10s, cancel начинается за 1s; body chunks не сбрасывают timer, при неуспехе уничтожается sandbox своей session. Stop-confirmation budget не продлевает выполнение. Общий deadline учитывает очередь/накладные расходы; kill-path проверяется реально.

Runner heartbeat/lease гарантирует наблюдение владения, а не exactly-once side effect. После утраты lease старый worker не может обновить результат/progress. Следующий worker не повторяет запись при неизвестном исходе; сначала inspect, иначе outcome_unknown. Terminal результат сохраняется атомарно с освобождением lease; progress updated только для достоверного Check passed в правильном context.

Проверка и reset используют ту же сессионную очередь, что execute. Самовольное повышение epoch/доступа в callback отвергается app. Redis не является обязательной зависимостью; для job/admission достаточно ограниченных таблиц PostgreSQL с транзакционными резервами и cleanup.

## 11. Эксплуатационная приёмка

До включения флагов проверяются: отказ в доступе к main DB/host/чужим sandbox; CPU/RAM/PID/disk и прекращение запроса; очередь и резерв checker slots; cleanup после crash; TLS/target allowlist; маскирование credentials; backup/restore основной БД с историей; совместимость pinned release/template.

Минимальный capacity-прогон: занять логические learner schema slots, проверить резерв checker schema и execution slot; команды сверх running/queue лимита; тяжёлый SELECT, schema reset и общий storage limit. Параллельно проверить чтение/login/обычный тренажёр на том же VPS, измерить P95 и RSS/CPU/storage всех процессов. Отдельно проверить ACL двух learner roles/checker, запрет schema-qualified relations и общий PG restart с resourceEpoch/неизвестной записью. Зафиксировать hardware/config и время восстановления; число пользователей не обещать без отчёта.

Content/fixture/check schemas, template endpoint schemas, SQL AST capability validation и migrations должны иметь machine-readable версии в репозитории при реализации. Этот документ определяет их обязательные поля и семантику; не заменяет компилируемые DTO и тесты.
