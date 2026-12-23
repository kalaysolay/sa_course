# AnalystGym backend

Java 21 / Spring Boot 3.4 модульный монолит: тренажёр (фазы 0–4, в проде на
analystgym.pro) и блочные интерактивные курсы (фаза 5, этапы 1–2 и локальный REST).
Общий обзор и статус проекта: [`../README.md`](../README.md), план:
[`../tasks-mockup/docs/roadmap.md`](../tasks-mockup/docs/roadmap.md).

## Структура

- `settings.gradle` — список модулей; `build.gradle` — общие настройки
  (Java 21 toolchain, UTF-8, JUnit5) и центральный BOM Spring Boot
  (версии библиотек только там, в модулях версий нет).
- `app/` — точка входа, `HostProductFilter`, `/api/health`, rate limit, SEO-страницы,
  региональные цены, команды `--bootstrap-admin`/`--bootstrap-staff`,
  управляемый REST-рантайм, syncMockup.
- `modules/*` — 12 продуктовых модулей: identity, catalog, practice, review,
  assessment, quality, content, courses, labs, notify, billing, admin.
- `labs-runtime/` — отдельный рантайм учебных сред: supervisor, HTTP-стенд
  `applications@1`, учебный SQL (schema/role, JSQLParser, checker).
- `shared/kernel` — общие примитивы (`Result`); `shared/persistence` —
  Flyway-миграции V1–V34.

## Локальная разработка

Локальная разработка без Docker: `sh ./gradlew :app:bootRun` (нужны JDK 21
и запущенный postgres; redis коду не нужен — лимиты в памяти). Для локального
HTTP использовать bootRun с тестовой БД и APP_COOKIES_SECURE=false
(подключение к БД: `APP_DB_URL`, `APP_DB_USER`, `APP_DB_PASSWORD`).

Локальный `:app:bootRun` автоматически включает интерактивные курсы и управляемый
REST supervisor, устанавливает библиотеки рантайма и создаёт отдельный случайный
служебный секрет на время запуска. Он работает и при запуске bootRun из IDE.
Явно заданные переменные окружения имеют приоритет над локальными значениями.

Локальный `bootRun` автоматически восстанавливает зависшее состояние REST после
прерывания приложения. Проверяются отсутствие старых supervisor/target JVM и
исключительное владение локальной БД; сохранённые результаты курса не меняются.
`LABS_CONTROL_LOCAL_RECOVERY_ENABLED=false` отключает восстановление. Оно разрешено
только для PostgreSQL на loopback и по умолчанию выключено для обычного JAR/Docker.

Поддомены локально: `127.0.0.1 practice.local course.local` в hosts
+ правка доменов в `deploy/Caddyfile`. Без поддоменов — просто
`localhost:8080` (продукт по умолчанию `practice`).

## Проверки

Проверки пакета безопасности: `sh ./gradlew build :app:integrationTest`
(для integrationTest нужен Docker) и
`node --test ../tasks-mockup/tests/session.test.cjs`.
При старом Testcontainers и новом Docker можно передать JVM-свойство
`-Dapi.version=1.44` через `JAVA_TOOL_OPTIONS`; Docker endpoint берётся из
активного контекста (`DOCKER_HOST` при необходимости).

## Docker и прод

Инструкция для VPS/HTTPS, настройки окружения, обновление и восстановление:
[`../deploy/DEPLOY.md`](../deploy/DEPLOY.md). Compose принудительно включает
Secure-куки, поэтому вход через него проверяется за HTTPS/Caddy.

```bash
# 1. Статика макета подтянется сама при сборке (таска syncMockup).
# 2. Конфигурацию предварительно заполнить по deploy/DEPLOY.md.
docker compose --env-file ../deploy/.env -f ../deploy/docker-compose.yml build app
docker compose --env-file ../deploy/.env -f ../deploy/docker-compose.yml up -d --no-build --pull missing
# 3. Открыть настроенный HTTPS-домен; /api/health — проверка HTTP API.
```

| Что | Где | Значение |
|---|---|---|
| app | compose / bootRun | `:8080` |
| postgres | compose | `:5432`, volume `pgdata` |
| redis | compose | `:6379` (коду не нужен, лимиты в памяти) |
| caddy | compose | `:80`, `:443` |
| секреты | `deploy/.env` | см. `deploy/.env.example` (в git только example) |

### Первый администратор

Первого администратора создаёт отдельная серверная команда: задать
`APP_DB_URL`, `APP_DB_USER`, `APP_DB_PASSWORD`, `APP_BOOTSTRAP_ADMIN_EMAIL`
и `APP_BOOTSTRAP_ADMIN_PASSWORD` в окружении и выполнить
`java -jar app/build/libs/app-0.1.0.jar --bootstrap-admin` после миграций БД.
Команда не запускает HTTP/воркеры, отказывается повышать существующий аккаунт
и не работает при наличии SUPERADMIN. После запуска удалить bootstrap-пароль
из окружения. `APP_ADMIN_EMAILS` больше не используется. Следующие роли
выдаются через `PUT /api/admin/users/{id}/role` (поля `role`, `expectedRole`).

## Админка и контент задач

Серверная админка доступна на `/admin.html`; роль проверяется API, локальные
правки макета на данные БД не влияют. Контент защищён версиями (V13):
изменение требует `version` из последнего GET, конфликт возвращает 409.
`GET /api/tasks/{id}/detail` возвращает версию задачи, `POST /api/attempts`
принимает её в `taskVersion`. Эталоны загружаются только через защищённый
`/reference`; файлы `data-tasks-*.js` в JAR не включаются. Публикация требует
заполненного условия, результата, рубрики, эталона и стартовых вкладок.
Полный контракт и роли: `../tasks-mockup/docs/product-spec.md`, руководство:
`../tasks-mockup/docs/admin-guide.md`.

## Ревью: очередь и лимиты

V14 (пакет 7–10): submit требует `Idempotency-Key` и неизменяемое тело.
Квота Free включает работу в очереди, failed освобождает место. Все входы
проверки фиксируются при submit; журнал и расходы видны персоналу качества.
Владелец получает только сохранённое публичное условие.

| Переменная | По умолчанию | Назначение |
|---|---|---|
| REVIEW_MAX_SOLUTION_CHARS | 20000 | Сумма исходного содержимого вкладок |
| REVIEW_MAX_INPUT_BYTES | 64000 | UTF-8 байты system+user на вызов |
| REVIEW_MAX_OUTPUT_TOKENS | 2000 | max_tokens в HTTP |
| REVIEW_TOKEN_BUDGET | 160000 | Бюджет попытки со всеми повторами |
| REVIEW_MAX_CALLS | 6 | Все обращения, включая неизвестный исход |
| REVIEW_QUEUE_ENABLED | true | Планировщик (false для тестов/обслуживания) |
| REVIEW_WORKERS | 2 | Параллельные обработки на инстанс, 1–32 |
| REVIEW_LEASE_SECONDS | 30 | Срок захвата |
| REVIEW_HEARTBEAT_MS | 1000 | Продление; значительно короче lease |
| REVIEW_POLL_MS | 500 | Поиск работы |
| REVIEW_MAX_TRIES | 3 | Максимум захватов job |
| REVIEW_RETRY_SECONDS | 2 | Начальная пауза, затем удваивается |

Резерв вызова: байты входа + 1024 + maxOutputTokens. Известный usage заменяет
резерв, неизвестный сохраняет его целиком. Это техническая оценка, не денежный
лимит. Повтор прерванного внешнего вызова может быть платным.
Истёкшие lease восстанавливаются автоматически, готовая часть агента берётся
из журнала. Перед V14 остановить старые воркеры: незавершённые попытки без
плана станут failed (`legacy_review_requires_resubmit`). Готовые ревью
сохраняются; исторический контекст старых попыток может отсутствовать.

Mock теперь явно демонстрационный и ограничен; настоящая модель не объявляется
откалиброванной. Методика: `../tasks-mockup/docs/review-calibration.md`.

## Диагностика, жалобы и уведомления

V15 (аудит 11–13): прохождения диагностики фиксируют банк и прогресс;
старый POST `/api/assessment/submissions` заменён стартом `/runs`, сохранением
`PUT /runs/{id}` и финишем `/runs/{id}/finish`. Гостевой доступ — секрет
X-Assessment-Token на 7 дней, привязка после входа через `/runs/{id}/claim`.
Жалобы исправляют ревью или назначают повтор; история исходного результата
сохраняется. Уведомления `/api/notifications` доступны сразу; письма ждут
SMTP в outbox. Для реальной доставки задать APP_MAIL_ENABLED=true, APP_MAIL_FROM,
APP_SITE_BASE_URL и MAIL_*; таймауты SMTP по 10 с. Обновить клиент вместе с сервером.

Настройки: ASSESSMENT_GUEST_DAYS=7 (1–30), QUALITY_RECHECK_ENABLED=true,
QUALITY_RECHECK_POLL_MS=2000, NOTIFICATION_MAX_TRIES=5,
NOTIFICATION_RETRY_SECONDS=30, NOTIFICATION_LEASE_SECONDS=120,
NOTIFICATION_POLL_MS=1000. При выключенной почте очередь не помечается доставленной.

## Интерактивные курсы и учебный REST

### Демо-курс REST API

Flyway-миграция `V29__rest_api_demo_course.sql` добавляет готовый черновик
`REST API: демо-курс` (slug `rest-api-demo`, ID `de000000-0000-4000-8000-000000000001`).
В нём один модуль и три урока; тесты и тренажёры размещены прямо между текстами:

1. Текст и REST-практика: `POST /token`, затем `GET /applications/1` с выданным Bearer-токеном.
2. Текст, тест на два вопроса, завершающий текст.
3. Текст, тест на три вопроса, REST-практика с `status`, `page`, `pageSize`, `sort`.

Два теста включают правильные ответы и объяснения, два тренажёра — эталоны
и критерии проверки. Общий набор данных содержит шесть заявок с разными статусами.
Миграция выполняется при обычном старте приложения, существующее содержание не меняет.
Повторный старт не дублирует демо и не перезаписывает авторские правки.

Редактор: `/admin-courses.html?id=de000000-0000-4000-8000-000000000001`.
V30 добавляет отдельные подготовленные HTTP-блоки «Получите токен» и «Запросите
заявку», без выбора шага и смены пути вручную. Блоки используют одну среду,
сохраняя независимые черновики. Новая редакция демо закрепляется в черновике;
предыдущие публикации и прохождения остаются прежними. После проверки эталона
опубликуйте новый релиз и начните новое прохождение для просмотра новой редакции.
V31–V34 развивают ту же демо-редакцию (подготовленные query-поля, JSON-тело
запроса токена, редактируемые запросы), подробности в roadmap.

Для публикации включите штатный REST-рантайм, откройте в редакторе раздел «Публикация»
и нажмите «Опубликовать»: эталоны тренажёров прогонятся сами. Миграция не подделывает
записи подтверждения эталонов и не создаёт пользователей.

### Учебный `/token`

Учебный `/token` поддерживает `client_credentials` с JSON-объектом строковых полей
(`application/json`) и OAuth-формой `application/x-www-form-urlencoded`:
`client_id=demo-client`, `client_secret=demo-secret`,
`scope=read` (по умолчанию) или `read write`. Это открытые реквизиты учебного клиента,
не секреты платформы. Выданные токены случайны и действуют только в своей среде/epoch.
Рантайм подставляет тот же токен в следующий запрос; значение маскируется до записи
ответа в журнал и не сохраняется в браузерном черновике. После успешного `/token`
интерфейс сохраняет ссылку с соответствующими правами и выбирает Bearer при
переходе к запросу защищённого ресурса. Сам `/token` всегда отправляется без Bearer.
Это учебный Client Credentials grant, без authorization code и refresh token.

Проверка миграции и реального рантайма: `:app:integrationTest --tests ru.analystgym.app.RestDemoCourseIntegrationTest`
(нужен Docker); HTTP-контракт `/token` проверяется в `:labs-runtime:test`.

### REST-рантайм в Docker

В Docker библиотеки supervisor включены в образ. Для включения задайте
`FEATURES_INTERACTIVE_LESSONS_ENABLED`, `LABS_ENABLED`, `LABS_REST_ENABLED`,
`LABS_CONTROL_LOCAL_ENABLED`, `LABS_CONTROL_MANAGED_ENABLED` в `true` и отдельный
`LABS_CONTROL_SECRET` (не менее 32 символов). Приложение запускает supervisor
само, в той же loopback-сети, и проверяет его heartbeat через `/actuator/health`.
Остановка приложения завершает дочерние среды и подтверждает смену поколения.
Одновременно запускать внешний supervisor для этого ресурса нельзя.
Занятое/неподтверждённое поколение автоматически не присваивается новому процессу.
В проде эти флаги по умолчанию выключены.

## Правила этого каталога

- Версии библиотек — только здесь (литералы в `app/build.gradle`),
  не размазывать по модулям.
- Новый модуль = строчка в `settings.gradle` + `build.gradle` с комментарием
  «что и в какой фазе» + пакет `ru.analystgym.<name>`.
- `processResources` всегда после `syncMockup`: в образе только свежая статика.
