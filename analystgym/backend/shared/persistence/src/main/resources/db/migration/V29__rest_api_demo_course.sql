-- Демо-данные: один курс REST API, три урока, два теста и два тренажёра.
-- Постоянные UUID связывают черновики с неизменяемыми редакциями.
-- Курс остаётся черновиком: публикация выполняется штатно после реальных REST-эталонов.
INSERT INTO lesson_courses(id,slug,title,description,audience,outcomes)
VALUES ('de000000-0000-4000-8000-000000000001','rest-api-demo','REST API: демо-курс',
    'Три коротких урока: авторизация, HTTP-запросы и ответы, фильтрация и пагинация. Тесты и практика встроены в текст уроков.',
    'Начинающие системные аналитики и все, кто знакомится с REST API.',
    '["Получать учебные данные и передавать Bearer-токен","Различать HTTP-методы и статусы","Использовать query-параметры фильтрации, сортировки и пагинации"]'::jsonb);

INSERT INTO lesson_course_addresses(slug,course_id)
VALUES ('rest-api-demo','de000000-0000-4000-8000-000000000001');

INSERT INTO lesson_modules(id,course_id,title,position)
VALUES ('de000000-0000-4000-8000-000000000002','de000000-0000-4000-8000-000000000001','Первые шаги с REST API',0);

INSERT INTO lesson_fixtures(id,kind,title,data)
VALUES ('de000000-0000-4000-8000-000000000301','rest','REST API: шесть учебных заявок',$json$
{
  "applications": [
    {
      "id": 1,
      "client": "Анна",
      "product": "GYM",
      "status": "NEW"
    },
    {
      "id": 2,
      "client": "Борис",
      "product": "GYM",
      "status": "APPROVED"
    },
    {
      "id": 3,
      "client": "Виктория",
      "product": "GYM",
      "status": "SUBMITTED"
    },
    {
      "id": 4,
      "client": "Дамир",
      "product": "GYM",
      "status": "APPROVED"
    },
    {
      "id": 5,
      "client": "Елена",
      "product": "GYM",
      "status": "NEW"
    },
    {
      "id": 6,
      "client": "Фарид",
      "product": "GYM",
      "status": "APPROVED"
    }
  ]
}
$json$::jsonb);

INSERT INTO lesson_fixture_revisions(id,fixture_id,kind,title,draft_version,data)
SELECT 'de000000-0000-4000-8000-000000000302',id,kind,title,draft_version,data
FROM lesson_fixtures WHERE id='de000000-0000-4000-8000-000000000301';

INSERT INTO lesson_activities(id,kind,author_config)
VALUES
('de000000-0000-4000-8000-000000000101','rest',$json$
{
  "kind": "rest",
  "title": "Получение OAuth-токена и Bearer-запрос",
  "instructions": "Выполните ровно два учебных вызова. Шаг «token»: отправьте POST /token с готовой формой client_credentials (demo-client / demo-secret, scope=read), без Bearer. Шаг «read»: смените метод на GET, путь на /applications/1, тело на «Нет». Bearer с полученным токеном выбирается автоматически после первого ответа. Выполните запрос и нажмите «Проверить». Ожидается заявка № 1 клиента Анна.",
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
      "instruction": "POST /token: отправьте готовую форму без Bearer. Ожидается 200 и token_type=Bearer."
    },
    {
      "id": "read",
      "instruction": "GET /applications/1: выберите этот шаг, уберите тело запроса и используйте выданный Bearer-токен. Ожидается 200."
    }
  ],
  "hints": [
    "Для /token используется Content-Type: application/x-www-form-urlencoded, а не JSON.",
    "demo-client и demo-secret — открытые реквизиты учебного клиента, не аккаунт AnalystGym.",
    "После получения токена Bearer выбирается автоматически. Для второго вызова смените метод, путь и режим тела на «Нет»."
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
$json$::jsonb),
('de000000-0000-4000-8000-000000000102','quiz',$json$
{
  "title": "Проверка: HTTP-запросы и ответы",
  "instructions": "Выберите один правильный ответ в каждом вопросе. Для зачёта ответьте верно на все вопросы; попытку можно повторить.",
  "passingPercent": 100,
  "questions": [
    {
      "id": "de000000-0000-4000-8000-000000000500",
      "type": "single",
      "prompt": "Какой HTTP-метод используют для чтения списка заявок?",
      "options": [
        {
          "id": "de000000-0000-4000-8000-000000000600",
          "text": "GET"
        },
        {
          "id": "de000000-0000-4000-8000-000000000601",
          "text": "POST"
        },
        {
          "id": "de000000-0000-4000-8000-000000000602",
          "text": "DELETE"
        }
      ],
      "correctOptionIds": [
        "de000000-0000-4000-8000-000000000600"
      ],
      "explanation": "GET читает представление ресурса. POST обычно используют для создания, DELETE — для удаления."
    },
    {
      "id": "de000000-0000-4000-8000-000000000501",
      "type": "single",
      "prompt": "Что означает HTTP-статус 401?",
      "options": [
        {
          "id": "de000000-0000-4000-8000-000000000610",
          "text": "Запрос успешно выполнен"
        },
        {
          "id": "de000000-0000-4000-8000-000000000611",
          "text": "Не предъявлены корректные данные авторизации"
        },
        {
          "id": "de000000-0000-4000-8000-000000000612",
          "text": "Ресурс создан"
        }
      ],
      "correctOptionIds": [
        "de000000-0000-4000-8000-000000000611"
      ],
      "explanation": "401 означает, что серверу нужны корректные данные авторизации. Успешное чтение обычно возвращает 200, создание — 201."
    }
  ]
}
$json$::jsonb),
('de000000-0000-4000-8000-000000000103','quiz',$json$
{
  "title": "Проверка: query-параметры",
  "instructions": "Выберите один правильный ответ в каждом вопросе. Для зачёта ответьте верно на все вопросы; попытку можно повторить.",
  "passingPercent": 100,
  "questions": [
    {
      "id": "de000000-0000-4000-8000-000000000502",
      "type": "single",
      "prompt": "Где в URL начинается строка query-параметров?",
      "options": [
        {
          "id": "de000000-0000-4000-8000-000000000620",
          "text": "После символа ?"
        },
        {
          "id": "de000000-0000-4000-8000-000000000621",
          "text": "После символа #"
        },
        {
          "id": "de000000-0000-4000-8000-000000000622",
          "text": "В теле JSON"
        }
      ],
      "correctOptionIds": [
        "de000000-0000-4000-8000-000000000620"
      ],
      "explanation": "Query начинается после ?. Символ & разделяет параметры, а # обозначает фрагмент URI."
    },
    {
      "id": "de000000-0000-4000-8000-000000000503",
      "type": "single",
      "prompt": "Как запросить только одобренные заявки в учебном API?",
      "options": [
        {
          "id": "de000000-0000-4000-8000-000000000630",
          "text": "/applications/APPROVED"
        },
        {
          "id": "de000000-0000-4000-8000-000000000631",
          "text": "/applications?status=APPROVED"
        },
        {
          "id": "de000000-0000-4000-8000-000000000632",
          "text": "/applications?approved=true"
        }
      ],
      "correctOptionIds": [
        "de000000-0000-4000-8000-000000000631"
      ],
      "explanation": "Учебный API поддерживает фильтр status. Значение APPROVED выбирает одобренные заявки."
    },
    {
      "id": "de000000-0000-4000-8000-000000000504",
      "type": "single",
      "prompt": "Что означает pageSize=2?",
      "options": [
        {
          "id": "de000000-0000-4000-8000-000000000640",
          "text": "Номер второй страницы"
        },
        {
          "id": "de000000-0000-4000-8000-000000000641",
          "text": "Не более двух элементов на странице"
        },
        {
          "id": "de000000-0000-4000-8000-000000000642",
          "text": "Всего в реестре две заявки"
        }
      ],
      "correctOptionIds": [
        "de000000-0000-4000-8000-000000000641"
      ],
      "explanation": "pageSize ограничивает размер страницы. Номер страницы задаёт page, а total в ответе показывает число записей после фильтрации."
    }
  ]
}
$json$::jsonb),
('de000000-0000-4000-8000-000000000104','rest',$json$
{
  "kind": "rest",
  "title": "Фильтрация и пагинация заявок",
  "instructions": "Получите первую страницу одобренных заявок: GET /applications со включёнными query-параметрами status=APPROVED, page=1, pageSize=2, sort=-id. Ожидаются заявки с ID 6 и 4, total=3. Авторизация не требуется. После выполнения нажмите «Проверить».",
  "template": {
    "id": "applications",
    "version": 1
  },
  "fixtureRevisionId": "de000000-0000-4000-8000-000000000302",
  "trainingAuth": "none",
  "starter": {
    "method": "GET",
    "pathTemplate": "/applications",
    "pathParameters": [],
    "query": [],
    "headers": [],
    "body": {
      "mode": "none"
    }
  },
  "editable": [
    "query"
  ],
  "steps": [
    {
      "id": "filter",
      "instruction": "Добавьте status, page, pageSize и sort в query-параметры, включите их и выполните запрос."
    }
  ],
  "hints": [
    "Параметры добавляются отдельными строками; знак ? в поле пути не нужен.",
    "Для сортировки по убыванию ID используйте sort=-id."
  ],
  "referenceActions": [
    {
      "stepId": "filter",
      "authSource": "none",
      "request": {
        "method": "GET",
        "pathTemplate": "/applications",
        "pathParameters": [],
        "query": [
          {
            "name": "status",
            "value": "APPROVED",
            "enabled": true
          },
          {
            "name": "page",
            "value": "1",
            "enabled": true
          },
          {
            "name": "pageSize",
            "value": "2",
            "enabled": true
          },
          {
            "name": "sort",
            "value": "-id",
            "enabled": true
          }
        ],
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
        "stepId": "filter",
        "method": "GET",
        "path": "/applications",
        "minimum": 1,
        "expectedStatus": 200
      },
      {
        "type": "response_status",
        "stepId": "filter",
        "status": 200
      },
      {
        "type": "response_json",
        "stepId": "filter",
        "responsePointer": "/total",
        "operator": "equals",
        "value": 3
      },
      {
        "type": "response_json",
        "stepId": "filter",
        "responsePointer": "/page",
        "operator": "equals",
        "value": 1
      },
      {
        "type": "response_json",
        "stepId": "filter",
        "responsePointer": "/pageSize",
        "operator": "equals",
        "value": 2
      },
      {
        "type": "response_json",
        "stepId": "filter",
        "responsePointer": "/items/0/id",
        "operator": "equals",
        "value": 6
      },
      {
        "type": "response_json",
        "stepId": "filter",
        "responsePointer": "/items/1/id",
        "operator": "equals",
        "value": 4
      },
      {
        "type": "response_json",
        "stepId": "filter",
        "responsePointer": "/items/0/status",
        "operator": "equals",
        "value": "APPROVED"
      },
      {
        "type": "response_json",
        "stepId": "filter",
        "responsePointer": "/items/1/status",
        "operator": "equals",
        "value": "APPROVED"
      },
      {
        "type": "created_resources",
        "count": 0
      }
    ]
  }
}
$json$::jsonb);

INSERT INTO lesson_activity_revisions(id,activity_id,kind,draft_version,author_config)
SELECT mapping.revision_id, a.id, a.kind, a.draft_version, a.author_config
FROM (VALUES
    ('de000000-0000-4000-8000-000000000101'::uuid,'de000000-0000-4000-8000-000000000201'::uuid),
    ('de000000-0000-4000-8000-000000000102'::uuid,'de000000-0000-4000-8000-000000000202'::uuid),
    ('de000000-0000-4000-8000-000000000103'::uuid,'de000000-0000-4000-8000-000000000203'::uuid),
    ('de000000-0000-4000-8000-000000000104'::uuid,'de000000-0000-4000-8000-000000000204'::uuid)
) AS mapping(activity_id,revision_id)
JOIN lesson_activities a ON a.id=mapping.activity_id;

INSERT INTO lesson_documents(id,course_id,lesson_id,document)
VALUES
('de000000-0000-4000-8000-000000000021','de000000-0000-4000-8000-000000000001','de000000-0000-4000-8000-000000000011',$json$
{
  "schemaVersion": 1,
  "lessonId": "de000000-0000-4000-8000-000000000011",
  "blocks": [
    {
      "id": "de000000-0000-4000-8000-000000000401",
      "type": "text",
      "section": "lecture",
      "content": {
        "format": "markdown",
        "source": "# OAuth-токен и Bearer-запрос\n\nСервер проверяет, кто выполняет запрос и какие действия ему разрешены. В этом уроке используем OAuth 2.0 **Client Credentials**: приложение предъявляет свои реквизиты, получает access token, затем передаёт его в заголовке `Authorization: Bearer <token>`.\n\n## 1. Получите токен\n\nОтправьте `POST /token` без Bearer-авторизации. Тело имеет тип `application/x-www-form-urlencoded`:\n\n```text\ngrant_type=client_credentials&client_id=demo-client&client_secret=demo-secret&scope=read\n```\n\n`demo-client` и `demo-secret` — открытые реквизиты учебного приложения. Это не ваш логин или пароль от платформы. Успешный ответ содержит `access_token`, `token_type: Bearer` и `scope: read`.\n\n## 2. Прочитайте защищённую заявку\n\nВыберите шаг **read**, смените метод на `GET`, путь на `/applications/1`, режим тела — на **Нет**. Bearer с полученным токеном выбирается автоматически после успешного `POST /token`.\n\nРантайм передаст **тот же токен** в заголовке `Authorization: Bearer <token>`. Ожидается `200 OK`, заявка с `id: 1`, клиент **Анна**, продукт **GYM**, статус **NEW**. Без токена сервер вернёт `401 Unauthorized`. Токен со scope `read` не разрешает запись: для неё нужен `read write`.\n\nТокен хранится только в памяти текущей учебной среды; в ответе интерфейса его значение скрыто. После сброса среды повторите получение токена. Не передавайте токены в URL и не публикуйте их в примерах.\n\nClient Credentials подходит для взаимодействия приложений. Вход пользователя через OAuth использует другой сценарий и в этом упражнении не рассматривается."
      }
    },
    {
      "id": "de000000-0000-4000-8000-000000000402",
      "type": "lab.rest",
      "section": "lecture",
      "required": true,
      "activityRevisionId": "de000000-0000-4000-8000-000000000201"
    }
  ]
}
$json$::jsonb),
('de000000-0000-4000-8000-000000000022','de000000-0000-4000-8000-000000000001','de000000-0000-4000-8000-000000000012',$json$
{
  "schemaVersion": 1,
  "lessonId": "de000000-0000-4000-8000-000000000012",
  "blocks": [
    {
      "id": "de000000-0000-4000-8000-000000000403",
      "type": "text",
      "section": "lecture",
      "content": {
        "format": "markdown",
        "source": "# Из чего состоит REST-запрос\n\nВ REST клиент обращается к ресурсам по URL и использует HTTP-методы. Заявки представлены ресурсом `/applications`, отдельная заявка — `/applications/1`.\n\n- `GET` — прочитать ресурс или коллекцию.\n- `POST` — создать ресурс или выполнить предусмотренное API действие.\n- `PUT` — передать новое представление ресурса.\n- `PATCH` — частично изменить ресурс.\n- `DELETE` — удалить ресурс.\n\nОтвет содержит статус, заголовки и, при необходимости, тело. `200 OK` означает успешное чтение, `201 Created` — создание ресурса, `400 Bad Request` — ошибку запроса, `401 Unauthorized` — отсутствие корректной авторизации, `404 Not Found` — отсутствие ресурса.\n\nПроверьте понимание в двух вопросах ниже."
      }
    },
    {
      "id": "de000000-0000-4000-8000-000000000404",
      "type": "quiz",
      "section": "lecture",
      "required": true,
      "activityRevisionId": "de000000-0000-4000-8000-000000000202"
    },
    {
      "id": "de000000-0000-4000-8000-000000000405",
      "type": "text",
      "section": "lecture",
      "content": {
        "format": "markdown",
        "source": "## После теста: читайте статус вместе с телом ответа\n\nСтатус описывает результат запроса в целом, а JSON уточняет детали. Например, `GET /applications/1` при успешной авторизации возвращает `200` и объект заявки. Если убрать токен, тот же запрос вернёт `401` и сообщение об ошибке авторизации.\n\nПеред обращением к API проверьте метод, путь и авторизацию. После ответа сопоставьте статус с ожидаемым результатом и прочитайте тело. Успех HTTP-вызова ещё не гарантирует, что получены именно нужные данные — это проверим в следующем уроке."
      }
    }
  ]
}
$json$::jsonb),
('de000000-0000-4000-8000-000000000023','de000000-0000-4000-8000-000000000001','de000000-0000-4000-8000-000000000013',$json$
{
  "schemaVersion": 1,
  "lessonId": "de000000-0000-4000-8000-000000000013",
  "blocks": [
    {
      "id": "de000000-0000-4000-8000-000000000406",
      "type": "text",
      "section": "lecture",
      "content": {
        "format": "markdown",
        "source": "# Query-параметры коллекции\n\nQuery-параметры уточняют запрос к ресурсу. Они идут после `?`, несколько параметров разделяются `&`:\n\n```http\nGET /applications?status=APPROVED&page=1&pageSize=2&sort=-id\n```\n\nВ учебном API доступны:\n\n- `status` — фильтр по `NEW`, `SUBMITTED` или `APPROVED`.\n- `page` — номер страницы, начиная с `1`.\n- `pageSize` — максимальное число элементов на странице, от `1` до `100`.\n- `sort=id` — по возрастанию ID; `sort=-id` — по убыванию.\n\nВ ответе `items` содержит текущую страницу, `total` — число записей после фильтрации до разбиения на страницы. По умолчанию используются `page=1`, `pageSize=20`, `sort=id`.\n\nВ наборе шесть заявок, из них одобрены три: **2, 4 и 6**. При `pageSize=2` и `sort=-id` первая страница одобренных заявок содержит **6 и 4**, а `total` равен **3**.\n\nСначала ответьте на три вопроса, затем соберите запрос в тренажёре. В этом упражнении авторизация отключена, чтобы сосредоточиться на query-параметрах."
      }
    },
    {
      "id": "de000000-0000-4000-8000-000000000407",
      "type": "quiz",
      "section": "lecture",
      "required": true,
      "activityRevisionId": "de000000-0000-4000-8000-000000000203"
    },
    {
      "id": "de000000-0000-4000-8000-000000000408",
      "type": "lab.rest",
      "section": "lecture",
      "required": true,
      "activityRevisionId": "de000000-0000-4000-8000-000000000204"
    }
  ]
}
$json$::jsonb);

INSERT INTO lesson_program_entries(id,course_id,module_id,title,objective,duration_minutes,preview,position,document_id)
VALUES
('de000000-0000-4000-8000-000000000011','de000000-0000-4000-8000-000000000001','de000000-0000-4000-8000-000000000002','Авторизация: учебный токен и Bearer-запрос','Получить учебные данные и прочитать защищённую заявку с Bearer-токеном.',15,true,0,'de000000-0000-4000-8000-000000000021'),
('de000000-0000-4000-8000-000000000012','de000000-0000-4000-8000-000000000001','de000000-0000-4000-8000-000000000002','HTTP-запрос и ответ','Различать HTTP-методы и статусы, закрепить материал тестом из двух вопросов.',10,true,1,'de000000-0000-4000-8000-000000000022'),
('de000000-0000-4000-8000-000000000013','de000000-0000-4000-8000-000000000001','de000000-0000-4000-8000-000000000002','Query-параметры: фильтрация и пагинация','Передать фильтр, сортировку и параметры страницы, получить две одобренные заявки.',20,true,2,'de000000-0000-4000-8000-000000000023');
