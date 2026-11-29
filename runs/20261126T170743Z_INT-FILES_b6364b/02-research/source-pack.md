# Источники к уроку 40

Прямые ссылки открыты и проверены в ходе подготовки урока.

| Утверждение в лекции | Источник и место | Границы применения |
| --- | --- | --- |
| Oracle Fusion умеет получать, импортировать и сверять банковские выписки в формате CAMT.053. В задокументированной процедуре требуется также определённое имя файла. | [Oracle Fusion Cloud Financials — Configure Bank Statement Processing](https://docs.oracle.com/en/cloud/saas/financials/faiib/configure-bank-statement-processing-bofa.html), описание интеграции и примечание про имя файла. | Конкретная банковская интеграция, требования к имени не универсальны. |
| Партнёр Microsoft может запросить выгрузку для сверки счёта через Microsoft Graph, дождаться готовности и скачать файлы из Azure Blob Storage по списку в манифесте. | [Microsoft Learn — Billed Invoice Reconciliation API v2](https://learn.microsoft.com/en-us/partner-center/developer/billed-invoice-reconciliation), разделы о статусе операции, манифесте и загрузке данных. | Этот программный интерфейс описывает сжатые файлы с записями JSON Lines. |
| CSV с запятыми и экранированием кавычками описан в RFC 4180. Наличие заголовка и кодировку следует согласовать явно. | [RFC 4180 — CSV](https://datatracker.ietf.org/doc/html/rfc4180), §2–3. | Информационный RFC. Учебный контракт использует LF, тогда как RFC описывает CRLF. |
| Обрыв передачи может оставить доступный частичный объект. | [AWS Transfer Family — Transferring files over a server endpoint using a client](https://docs.aws.amazon.com/transfer/latest/userguide/transfer-file.html), примечание о частичном объекте и событие PARTIAL_CLOSE. | Поведение документировано для AWS Transfer Family. Протокол с отдельным файлом готовности — решение учебного кейса. |

Авторские материалы из SRC-AUTHOR-MATERIALS в реестре помечены как недоступные. Формат поставки, сроки, обработка дельт и правила повторов Compliance заданы для упражнения. Содержимое примеров синтетическое.
