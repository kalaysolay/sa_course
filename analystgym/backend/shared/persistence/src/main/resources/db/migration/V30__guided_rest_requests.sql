-- Независимые черновики видимых HTTP-запросов одной учебной среды.
ALTER TABLE learning_drafts ADD COLUMN request_key varchar(50) NOT NULL DEFAULT '';
ALTER TABLE learning_drafts DROP CONSTRAINT learning_drafts_pkey;
ALTER TABLE learning_drafts ADD PRIMARY KEY (run_id,lesson_revision_id,placement_id,request_key);

-- Новая редакция демо: старые опубликованные снимки и прохождения сохраняются.
INSERT INTO lesson_activities(id,kind,author_config)
SELECT 'de000000-0000-4000-8000-000000000105','rest',$config$
{
  "kind": "rest",
  "title": "Получение токена и запрос заявки",
  "instructions": "Выполните два запроса в отдельных блоках ниже: сначала получите токен, затем запросите заявку. Токен будет передан во второй запрос автоматически. После обоих ответов нажмите «Проверить решение».",
  "template": {
    "id": "applications",
    "version": 1
  },
  "fixtureRevisionId": "de000000-0000-4000-8000-000000000302",
  "trainingAuth": "bearer",
  "starter": {
    "method": "POST",
    "pathTemplate": "/token",
    "pathParameters": [],
    "query": [],
    "headers": [],
    "body": {
      "mode": "raw",
      "mediaType": "application/x-www-form-urlencoded",
      "text": "grant_type=client_credentials&client_id=demo-client&client_secret=demo-secret&scope=read"
    }
  },
  "editable": [
    "method",
    "path",
    "body",
    "auth"
  ],
  "steps": [
    {
      "id": "token",
      "title": "Получите токен",
      "instruction": "Нажмите «Отправить запрос». Приложение отправит свои реквизиты и получит токен доступа. Ожидаемый ответ — HTTP 200.",
      "starter": {
        "method": "POST",
        "pathTemplate": "/token",
        "pathParameters": [],
        "query": [],
        "headers": [],
        "body": {
          "mode": "raw",
          "mediaType": "application/x-www-form-urlencoded",
          "text": "grant_type=client_credentials&client_id=demo-client&client_secret=demo-secret&scope=read"
        }
      },
      "editable": [
        "body"
      ],
      "authorization": "none"
    },
    {
      "id": "read",
      "title": "Запросите заявку",
      "instruction": "Теперь нажмите «Отправить запрос» в этом блоке. Он прочитает заявку № 1 с токеном, полученным выше. Ожидаемый ответ — HTTP 200 и данные клиента Анна.",
      "starter": {
        "method": "GET",
        "pathTemplate": "/applications/1",
        "pathParameters": [],
        "query": [],
        "headers": [],
        "body": {
          "mode": "none"
        }
      },
      "editable": [],
      "authorization": "read"
    }
  ],
  "hints": [
    "Первый запрос получает токен. До этого запроса Bearer не нужен.",
    "Второй запрос использует тот же токен; его значение подставляется автоматически."
  ],
  "referenceActions": [
    {
      "stepId": "token",
      "authSource": "none",
      "requestSource": "starter"
    },
    {
      "stepId": "read",
      "authSource": "session.read",
      "request": {
        "method": "GET",
        "pathTemplate": "/applications/1",
        "pathParameters": [],
        "query": [],
        "headers": [],
        "body": {
          "mode": "none"
        }
      }
    }
  ],
  "checks": {
    "kind": "rest_state",
    "rules": [
      {
        "type": "intentional_calls",
        "stepId": "token",
        "method": "POST",
        "path": "/token",
        "minimum": 1,
        "expectedStatus": 200
      },
      {
        "type": "response_status",
        "stepId": "token",
        "status": 200
      },
      {
        "type": "response_json",
        "stepId": "token",
        "responsePointer": "/access_token",
        "operator": "exists"
      },
      {
        "type": "response_json",
        "stepId": "token",
        "responsePointer": "/token_type",
        "operator": "equals",
        "value": "Bearer"
      },
      {
        "type": "response_json",
        "stepId": "token",
        "responsePointer": "/scope",
        "operator": "equals",
        "value": "read"
      },
      {
        "type": "intentional_calls",
        "stepId": "read",
        "method": "GET",
        "path": "/applications/1",
        "minimum": 1,
        "expectedStatus": 200
      },
      {
        "type": "response_status",
        "stepId": "read",
        "status": 200
      },
      {
        "type": "response_json",
        "stepId": "read",
        "responsePointer": "/id",
        "operator": "equals",
        "value": 1
      },
      {
        "type": "response_json",
        "stepId": "read",
        "responsePointer": "/client",
        "operator": "equals",
        "value": "Анна"
      },
      {
        "type": "created_resources",
        "count": 0
      }
    ]
  }
}
$config$::jsonb
WHERE EXISTS (SELECT 1 FROM lesson_activity_revisions WHERE id='de000000-0000-4000-8000-000000000201');

INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
SELECT 'de000000-0000-4000-8000-000000000205',id,kind,draft_version,author_config
FROM lesson_activities WHERE id='de000000-0000-4000-8000-000000000105';

-- Меняется только ссылка известного демо-задания. Остальные авторские блоки сохраняются.
WITH source AS (
    SELECT d.*
    FROM lesson_program_entries p JOIN lesson_documents d ON d.id=p.document_id
    WHERE p.course_id='de000000-0000-4000-8000-000000000001' AND p.id='de000000-0000-4000-8000-000000000011'
      AND EXISTS (SELECT 1 FROM jsonb_array_elements(d.document->'blocks') b
                  WHERE b->>'activityRevisionId'='de000000-0000-4000-8000-000000000201')
), rebuilt AS (
    SELECT s.*, (SELECT jsonb_agg(
        CASE WHEN b->>'activityRevisionId'='de000000-0000-4000-8000-000000000201'
             THEN jsonb_set(b,'{activityRevisionId}',to_jsonb('de000000-0000-4000-8000-000000000205'::text))
             WHEN b->>'type'='text' AND b#>>'{content,source}'='# OAuth-токен и Bearer-запрос

Сервер проверяет, кто выполняет запрос и какие действия ему разрешены. В этом уроке используем OAuth 2.0 **Client Credentials**: приложение предъявляет свои реквизиты, получает access token, затем передаёт его в заголовке `Authorization: Bearer <token>`.

## 1. Получите токен

Отправьте `POST /token` без Bearer-авторизации. Тело имеет тип `application/x-www-form-urlencoded`:

```text
grant_type=client_credentials&client_id=demo-client&client_secret=demo-secret&scope=read
```

`demo-client` и `demo-secret` — открытые реквизиты учебного приложения. Это не ваш логин или пароль от платформы. Успешный ответ содержит `access_token`, `token_type: Bearer` и `scope: read`.

## 2. Прочитайте защищённую заявку

Выберите шаг **read**, смените метод на `GET`, путь на `/applications/1`, режим тела — на **Нет**. Bearer с полученным токеном выбирается автоматически после успешного `POST /token`.

Рантайм передаст **тот же токен** в заголовке `Authorization: Bearer <token>`. Ожидается `200 OK`, заявка с `id: 1`, клиент **Анна**, продукт **GYM**, статус **NEW**. Без токена сервер вернёт `401 Unauthorized`. Токен со scope `read` не разрешает запись: для неё нужен `read write`.

Токен хранится только в памяти текущей учебной среды; в ответе интерфейса его значение скрыто. После сброса среды повторите получение токена. Не передавайте токены в URL и не публикуйте их в примерах.

Client Credentials подходит для взаимодействия приложений. Вход пользователя через OAuth использует другой сценарий и в этом упражнении не рассматривается.'
             THEN jsonb_set(b,'{content,source}',to_jsonb('# Авторизация в REST API

Защищённый API проверяет, кому разрешено читать данные. Для этого клиент передаёт **токен доступа** — строку, которая подтверждает его права.

Сначала приложение получает токен: отправляет `POST /token` со своими учебными реквизитами. Сервер отвечает `200 OK` и выдаёт токен.

Затем приложение запрашивает данные: отправляет `GET /applications/1`, добавив заголовок `Authorization: Bearer <token>`. Сервер проверяет токен и возвращает заявку.

Ниже эти запросы разделены на два блока. Метод, путь и формат тела уже подготовлены. Выполните первый запрос, посмотрите ответ, затем выполните второй. Токен передаётся между блоками автоматически.

В форме первого запроса `client_id` обозначает приложение, `client_secret` подтверждает его реквизиты, `scope=read` запрашивает право чтения. В учебном стенде используются открытые реквизиты `demo-client` / `demo-secret`.

Это сценарий OAuth Client Credentials: токен получает приложение. Без токена защищённый запрос вернул бы `401 Unauthorized`.'::text))
             ELSE b END ORDER BY ordinal)
        FROM jsonb_array_elements(s.document->'blocks') WITH ORDINALITY AS items(b,ordinal)) AS blocks
    FROM source s
), inserted AS (
    INSERT INTO lesson_documents(id,course_id,lesson_id,document)
    SELECT 'de000000-0000-4000-8000-000000000025',course_id,lesson_id,jsonb_set(document,'{blocks}',blocks) FROM rebuilt
    RETURNING id,course_id,lesson_id
), updated AS (
    UPDATE lesson_program_entries p SET document_id=i.id FROM inserted i
    WHERE p.course_id=i.course_id AND p.id=i.lesson_id RETURNING p.course_id
)
UPDATE lesson_courses SET draft_version=draft_version+1 WHERE id IN (SELECT course_id FROM updated);
