# AnalystGym

SaaS-платформа для системных и бизнес-аналитиков (analystgym.pro). Два продукта:

- **Практика** (`practice.*`): задачи по интеграциям, БД, системному дизайну и
  требованиям, решение текстом и диаграммами, ревью двумя ИИ-агентами по рубрике.
  Плюс диагностика уровня, подборки, жалобы на ревью, квота Free и заявки на пакет и командный формат.
- **Курсы** (`course.*`): блочные интерактивные уроки (текст, медиа, тесты, учебный
  REST API, позже SQL). Курс «Системный аналитик до мидла» импортируется из `output/`
  родительского репозитория.

## Статус (2026-12-21)

- Тренажёр (фазы 0–4) готов и работает в проде.
- Курсы: редактор, публикация, медиа, тесты и прогресс готовы; учебный REST работает
  локально; SQL-рантайм есть только в `labs-runtime`. В проде флаги labs выключены.
- Локально опубликован курс из 10 модулей и 99 уроков.
- Оплата не подключена, вместо неё предзапись.

Подробный статус и открытые пункты: [roadmap](tasks-mockup/docs/roadmap.md),
журнал фазы 5: [interactive-lessons-implementation-status](tasks-mockup/docs/interactive-lessons-implementation-status.md).

## Структура каталога

| Каталог | Что внутри |
|---|---|
| [`backend/`](backend/README.md) | Java 21, Spring Boot 3.4, Gradle: модульный монолит, Flyway V1–V34, `labs-runtime` |
| [`tasks-mockup/`](tasks-mockup/README.md) | Фронтенд продукта (vanilla JS), при сборке копируется в `backend/.../static` |
| [`tasks-mockup/docs/`](tasks-mockup/docs/) | Основная документация: product-spec, architecture, roadmap, admin-guide, спецификации интерактивных уроков, OpenAPI и JSON Schema |
| [`admin-mockup/`](admin-mockup/README.md) | Отдельный кликабельный макет редакторской на localStorage, к API не подключён |
| [`deploy/`](deploy/DEPLOY.md) | Docker Compose, Caddy, инструкции DEPLOY, RELEASES, FIRST-RELEASE, DEPLOY-ACCESS, SEO, скрипты релиза и бэкапа |
| [`reference-solutions/`](reference-solutions/README.md) | Эталоны и аудит 16 задач, открытые вопросы к условиям (`QUESTIONS.md`) |
| [`tools/`](tools/README.md) | Экономическая модель, smoke-проверки релиза, импорт курса в локальный стенд (`course-demo/`) |
| [`docs/`](docs/economics.md) | Экономика B2C |
| `local-course-demo/` | Рабочие артефакты локального импорта курса (дампы, отчёты). Не исходники, в `.gitignore` |

## Документация

| Документ | О чём |
|---|---|
| [product-spec.md](tasks-mockup/docs/product-spec.md) | Что строим: роли, юзкейсы, контракты API |
| [architecture.md](tasks-mockup/docs/architecture.md) | Архитектура и ADR |
| [roadmap.md](tasks-mockup/docs/roadmap.md) | План и журнал работ, текущий статус в начале |
| [admin-guide.md](tasks-mockup/docs/admin-guide.md) | Руководство по админке |
| [review-calibration.md](tasks-mockup/docs/review-calibration.md) | Методика калибровки ИИ-ревью |
| `interactive-lessons-*.md` | Спецификация, контракты, защита, готовность и журнал реализации курсов |
| [learning-scenarios-http-sql.md](tasks-mockup/docs/learning-scenarios-http-sql.md) | Учебные сценарии HTTP и SQL |
| [backend/README.md](backend/README.md) | Запуск backend, переменные, рантайм REST |
| [deploy/DEPLOY.md](deploy/DEPLOY.md) | Прод: VPS, HTTPS, обновление и восстановление |

Копия `tasks-mockup/` в `backend/app/src/main/resources/static/` генерируется сборкой
и лежит в `.gitignore`: документацию правьте в `tasks-mockup/docs/`.

## Быстрый запуск

- Backend: `cd backend && sh ./gradlew :app:bootRun` (JDK 21, локальный PostgreSQL,
  `APP_DB_URL`, `APP_DB_USER`, `APP_DB_PASSWORD`, `APP_COOKIES_SECURE=false`), порт `:8080`.
- Только фронт без backend: `start-mockup.bat`, затем http://127.0.0.1:5180.
- Локальный курс: `start-course-demo.bat` при запущенном backend.
- Проверки: `sh ./gradlew build :app:integrationTest` (нужен Docker) и
  `node --test tasks-mockup/tests/*.test.cjs`.
- Прод: `deploy/docker-compose.yml`, подробно в [DEPLOY.md](deploy/DEPLOY.md).
