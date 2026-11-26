# Источники урока 36

Публичные страницы проверены 26.11.2026. Авторские материалы из реестра недоступны. Системы, сроки и идентификаторы в примерах Compliance условны.

| Утверждение | Первичный источник и граница применимости |
| --- | --- |
| HTTP допускает исполнение операции позже. Ответ 202 подтверждает приём на обработку, итог может быть успешным или ошибочным. | [IETF, RFC 9110 §15.3.3](https://www.rfc-editor.org/rfc/rfc9110.html#name-202-accepted). Срок и способ проверки результата задаёт контракт конкретного API. |
| Фоновую операцию можно сохранить, вернуть ссылку на статус и дать клиенту опрашивать её. При потере ответа повтор с тем же ключом может вернуть ранее созданную операцию. | [Microsoft Azure Architecture Center, Asynchronous Request-Reply](https://learn.microsoft.com/en-us/azure/architecture/patterns/asynchronous-request-reply). Документ описывает один из вариантов реализации. |
| Брокер позволяет отправителю и обработчику работать в разное время. В стандартной очереди SQS возможны дубли и доставка вне порядка. | [AWS, Amazon SQS standard queues](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/standard-queues.html). Условия других типов очередей проверяются отдельно. |
| Файловый пакет форматируют, передают и импортируют. Для контроля важен результат обработки пакета в целевой системе. | [Oracle, File-Based Data Import for ERP](https://docs.oracle.com/en/solutions/import-data-for-enterprise-resource-planning/). Oracle иллюстрирует полный цикл. Формат и расписание примера Compliance условны. |
| DB-представление задаёт согласованный набор данных, получаемый запросом. При логической репликации копируются данные и их изменения, изменение схемы требует отдельной координации. | [PostgreSQL 18, CREATE VIEW](https://www.postgresql.org/docs/18/sql-createview.html), [логическая репликация](https://www.postgresql.org/docs/18/logical-replication.html), [ограничения репликации](https://www.postgresql.org/docs/18/logical-replication-restrictions.html). Конкретные гарантии относятся к PostgreSQL 18. |

Требования к сверке, ограничения на права и критерии приёмки в примерах — проектные решения, выведенные из условий упражнения. Для границ предметной области использованы project/compliance/facts.md и учебный контракт project/compliance/system-analysis/api-contract.md. Бизнес-факты проекта и предлагаемые интеграции разделены в каноническом обзоре.
