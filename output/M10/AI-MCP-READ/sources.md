# Источники урока 97

Первичные страницы доступны и проверены 14.12.2026. Редакция протокола MCP — `2025-11-25`, версия Python SDK — `1.26.0`.

| Утверждение в уроке | Основание и локатор |
| --- | --- |
| Клиент поддерживает сеанс с сервером, а сервер предоставляет инструменты. | Core Components → Clients и Servers. [MCP Architecture](https://modelcontextprotocol.io/specification/2025-11-25/architecture#core-components) |
| В stdio клиент запускает сервер дочерним процессом. Запросы поступают в `stdin` сервера, ответы идут через его `stdout`, а диагностика может идти в `stderr`. | Раздел stdio. [MCP Transports](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports#stdio) |
| Клиент начинает с `initialize`. Стороны обмениваются версиями, возможностями и сведениями о реализациях. Клиент проверяет версию ответа и после успешного согласования отправляет `notifications/initialized`. | Initialization и Version Negotiation. [MCP Lifecycle](https://modelcontextprotocol.io/specification/2025-11-25/basic/lifecycle#initialization) |
| `tools/list` возвращает определения с `name` и `inputSchema`. В `tools/call` передаются имя и аргументы. `content`, `structuredContent` и `isError` описывают результат инструмента. | Protocol Messages и Tool Result. [MCP Tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) |
| `stdio_client` и `ClientSession` связывают клиент с сервером. Метод `initialize()` проверяет поддерживаемую версию и отправляет уведомление о готовности. `list_tools()` и `call_tool()` посылают соответствующие запросы. Для простого возвращаемого типа SDK даёт структурированный объект с полем `result`. | Writing MCP Clients, Structured Output и Parsing Tool Results. [MCP Python SDK 1.26.0](https://pypi.org/project/mcp/1.26.0/) · [Исходный код ClientSession, v1.26.0](https://github.com/modelcontextprotocol/python-sdk/blob/v1.26.0/src/mcp/client/session.py) |
| Вызов, фактический результат инструмента и последующий текст модели можно сопоставить отдельно. OpenAI показывает этот ход для своего API. | The tool calling flow. [OpenAI Function calling](https://developers.openai.com/api/docs/guides/function-calling#the-tool-calling-flow) |

## Учебные основания

- Л4, LO4, карточка JOIN, Z4 и лаборатория в `docs/M10-spec.md` определяют данные снимка, фиксированный SQL, имена, аргументы и границу задания. Скрипт в пакете взят из блока Python лаборатории.
- §3 ключа урока 63 в `output/M07/SQL-JOIN-BASIC/answers.md` задаёт запрос, порядок, четыре поля и эталонные строки. В практике есть ссылка на копию этого раздела для сверки после вызова.

## Проверка реализации

Значение `L63` в схеме, выбранный `LEFT JOIN`, форма строки `content[0].text` и дублирование полезной нагрузки в `structuredContent.result` относятся к этой лаборатории и проверяются по фактическому запуску. Версия протокола берётся из ответа `initialize`, версия сервера — из `serverInfo.version`, версия пакета SDK — из метаданных установленного пакета. Журнал запуска и его разбор находятся в ключе урока 97.
