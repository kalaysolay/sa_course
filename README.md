# Course Publisher

Пайплайн выпуска уроков по бизнес- и системному анализу на сквозном проекте Compliance. Codex выполняет авторские стадии, Node.js готовит задания и собирает Lesson Package, а Course Viewer открывает готовые лекции локально.

## Переезд на новый компьютер

Установите Codex Desktop и войдите в рабочий аккаунт. Перенесите репозиторий `sa_course` со свежим коммитом. Если коммит уже есть на GitHub, клонируйте `https://github.com/kalaysolay/sa_course.git`. Для локального коммита нужна копия репозитория вместе с `.git` или предварительная отправка коммита в GitHub. Откройте папку репозитория в Codex и отправьте запрос с фактическим путём к файлу:

> Прочитай `C:\Projects\sa_course\README.md` и выполни раздел «Настройка для Codex». Установи недостающее, подключи Google Drive и проверь окружение. Генерацию урока начни по моему следующему запросу.

Первое подключение Google Drive может потребовать входа в Google и подтверждения доступа владельцем аккаунта. Если плагин уже доступен в новом чате, Codex сразу проверит трекер.

## Настройка для Codex

Выполни шаги ниже. Команды PowerShell приведены для Windows, на macOS и Linux используй `npm` вместо `npm.cmd` и пути с `/`.

### 1. Найди корень проекта и проверь инструменты

1. Проверь `git --version`, `node --version` и `npm.cmd --version`. Нужны Git, Node.js 20 или новее и npm. На Windows установи недостающие инструменты командами ниже. Если WinGet недоступен, возьми установщик с официальной страницы проекта. После установки обнови `PATH` для текущего процесса или открой новую сессию Codex и повтори проверку версий. [Загрузка Git](https://git-scm.com/install/) · [Загрузка Node.js](https://nodejs.org/en/download)

   ```powershell
   winget install --id Git.Git --exact --source winget
   winget install --id OpenJS.NodeJS.LTS --exact --source winget
   ```

2. Возьми родительский каталог указанного `README.md` и определи корень командой `git -C "<каталог README>" rev-parse --show-toplevel`. Проверь, что в нём есть `AGENTS.md`, `publisher.yaml`, `package-lock.json`, `scripts/publisher.mjs` и `viewer/server.mjs`. Выполняй команды из этого корня. Если прислан отдельный файл README, используй существующий checkout `sa_course` или клонируй репозиторий по адресу выше.
3. Выполни `npm.cmd ci` из корня. `postinstall` подготовит Mermaid и PlantUML в `viewer/public/vendor/` из версий в `package-lock.json`. Для основного режима используется сессия Codex Desktop, поэтому отдельный `OPENAI_API_KEY` не нужен. `scripts/bootstrap-seed.mjs` предназначен для создания начальных данных. При переносе бери `course/`, `project/`, `runs/` и `output/` из checkout с актуальным состоянием курса.

### 2. Найди скиллы, агентов и каталоги

| Что нужно | Путь от корня |
|---|---|
| Правила оркестратора и запуск из чата | [`AGENTS.md`](AGENTS.md) и [`docs/codex-native-workflow.md`](docs/codex-native-workflow.md) |
| Скиллы по стадиям | [`skills/README.md`](skills/README.md) и `skills/*/SKILL.md` |
| Контракты ролей | `agents/*/AGENT.md` |
| Промежуточные артефакты и задания текущего запуска | `runs/<runId>/codex-tasks/00-dispatch.md` и файлы рядом |
| Готовая лекция, практика и материалы | `output/<moduleId>/<topicId>/` |
| Точка входа вьюера | [`viewer/server.mjs`](viewer/server.mjs) |

Открой `AGENTS.md` и контракт lean-производства. Скиллы и роли доступны из репозитория по указанным путям. При запуске передавай нужный `SKILL.md` и `AGENT.md` каждой роли вместе с её пакетом задач. Для этого пайплайна достаточно файлов из Git. Если `output/` или `runs/` отсутствуют, создай каталоги внутри этого checkout и проверь, есть ли ожидаемые пакеты и запуски в перенесённом коммите.

### 3. Подключи Google Drive и проверь трекер

1. Возьми `course_tracker.spreadsheet_id`, `sheet_name` и схему колонок из `publisher.yaml`. Если инструменты Google Drive уже доступны в чате, проверь их запросом к таблице.
2. Если инструментов нет, найди официальный **Google Drive** в разделе **Plugins** Codex Desktop. Воспользуйся доступным действием установки или открой карточку плагина для установки и подключения. Для входа и OAuth выбери Google-аккаунт с правами редактора трекера. Если интерфейс требует нажатия пользователя, доведи настройку до окна установки или входа и сообщи, какое действие ждёт подтверждения. После подключения открой новый чат в корне проекта, чтобы загрузить инструменты. [Установка плагинов в Codex](https://learn.chatgpt.com/docs/plugins#install-and-use-a-plugin)
3. Прочитай метаданные таблицы через Google Drive MCP. Убедись, что доступны листы `План лекций` и `Документация`. На `План лекций` прочитай `H4:H5` и проверь заголовок `Topic ID`. Для будущего обновления проверь, что подключённый аккаунт имеет права редактора и доступны инструменты записи Sheets. Пробную запись в трекер при настройке не делай.
4. Если доступ блокируется настройками аккаунта или рабочего пространства, заверши локальные проверки и укажи, почему онлайн-трекер недоступен. Для выпуска без MCP используй локальный XLSX по правилам [Codex-native workflow](docs/codex-native-workflow.md) и отметь, что обновление Google Sheets ожидает синхронизации.

### 4. Проверь запуск

Из корня проекта проверь чтение состояния курса и запусти тесты издателя:

```powershell
node ./scripts/publisher.mjs /course-status
node --test ./tests/integration.test.mjs
```

В отдельном процессе запусти вьюер с абсолютным путём к `output/` этого checkout:

```powershell
$courseOutput = (Resolve-Path -LiteralPath ./output).Path
node ./viewer/server.mjs $courseOutput
```

Открой `http://127.0.0.1:5177` или проверь GET `/api/lectures`. В ответе `root` должен совпадать с найденным `output`, а список должен содержать лекции, если в checkout есть готовые пакеты. Если порт занят другим процессом, запусти вьюер с `--port 5178` или другим свободным портом. Для последующих запусков также подходит `npm.cmd run viewer -- ./output` из корня или `start-viewer.bat` на Windows.

Сообщи пользователю абсолютные пути к корню, `viewer/server.mjs`, `output/` и `runs/`, URL работающего вьюера, результат тестов и состояние Google Drive. Если Google потребовал действий пользователя, укажи шаг, после которого можно повторить проверку доступа.

## Запуск урока из Codex

В чате проекта напишите «Запусти пайплайн и сгенерируй следующий урок» или «Запусти пайплайн для урока №14». Для конкретной темы можно указать `Topic ID` из `course/curriculum.yaml`.

Codex выбирает одну команду из трёх в зависимости от запроса:

```text
node ./scripts/publisher.mjs /prepare-codex-next
node ./scripts/publisher.mjs /prepare-codex-lesson 14
node ./scripts/publisher.mjs /prepare-codex-topic REQ-STAKEHOLDERS
```

При `CODEX_TASKS_READY` Codex открывает `runs/<runId>/codex-tasks/00-dispatch.md` и выполняет этапы по порядку. После авторских стадий он запускает `node ./scripts/publisher.mjs /finalize-codex-run <runId>`, выполняет пакет `06-tracker-updater`, проверяет опубликованный `lecture.md` во вьюере и возвращает путь к Lesson Package и результат обновления трекера. Если оркестратор возвращает блокирующий GAP, Codex сообщает его и останавливается на запрошенной теме. [Порядок производства](docs/codex-native-workflow.md)

## Вьюер и дополнительные режимы

Вьюер рекурсивно ищет `lecture.md` и показывает материалы рядом. Поле сверху меняет папку без перезапуска. Иллюстрации привязаны к выбранной папке и обновляются после обновления списка лекций. При прямом открытии `viewer/public/index.html` выберите папку кнопкой `...` в системном диалоге.

Для тестов используется fake adapter. Для отдельного запуска через OpenAI Responses API задай `OPENAI_API_KEY` в окружении и явно выбери `--adapter openai`. Модель по умолчанию задаётся в `publisher.yaml`. Для конкретного запуска можно переопределить модель и reasoning:

```powershell
node ./scripts/publisher.mjs /publish-topic REQ-ELICITATION --adapter openai --model gpt-5.6-sol --reasoning medium
```
