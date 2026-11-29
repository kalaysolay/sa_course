# Карта источников урока 39

Публичные источники проверены 26.11.2026. Примеры Compliance, значения ключей, offsets, сроки и SLO придуманы для урока. Пакет INT-SOAP доступен. Авторские материалы по INT-MQ недоступны. Открытый GAP-0009 относится к отсутствию прежнего пакета.

| Что подтверждаем | Источник и границы применения |
| --- | --- |
| Типы exchange, привязки и routing key | [RabbitMQ Exchanges](https://www.rabbitmq.com/docs/exchanges). Разбор относится к AMQP 0-9-1. |
| Очереди, подписка и ограничения наблюдаемого порядка | [RabbitMQ Queues](https://www.rabbitmq.com/docs/queues). Параллельное исполнение и повторная доставка могут изменить наблюдаемый порядок. |
| Независимость confirms и ack, возврат неподтверждённых доставок, requeue | [RabbitMQ Acknowledgements and Confirms](https://www.rabbitmq.com/docs/confirms). Confirm и успешная обработка находятся на разных участках обмена. |
| Dead-letter exchange и условия перенаправления | [RabbitMQ Dead Letter Exchanges](https://www.rabbitmq.com/docs/dlx). DLQ требует маршрута и очереди. |
| Хранение с повторным чтением есть и в RabbitMQ | [RabbitMQ Streams](https://www.rabbitmq.com/docs/streams). Сравнение в уроке касается обычной очереди RabbitMQ. |
| Ключ, значение, topic и partition, порядок записи и хранение после чтения | [Apache Kafka Introduction](https://kafka.apache.org/43/getting-started/introduction/). Привязка ключа к партиции зависит от стратегии и числа партиций. |
| Группы, offsets, lag, сброс позиции и отдельный режим share groups | [Apache Kafka Basic Operations](https://kafka.apache.org/43/operations/basic-kafka-operations/). В уроке разобраны обычные consumer groups. |
| Журнал, репликация, компакция и область exactly-once | [Apache Kafka Design](https://kafka.apache.org/43/design/design/). Транзакции Kafka могут объединять Kafka-выход и offsets. Для внешних систем нужна их поддержка или гарантии на прикладном уровне. |
| Значения acks, условия идемпотентного producer, retries | [Apache Kafka Producer Configs](https://kafka.apache.org/43/configuration/producer-configs/). Идемпотентная публикация не предотвращает все прикладные дубли. |
| Обработка потоков, сбор логов и метрик, обмен между системами | [Apache Kafka Use Cases](https://kafka.apache.org/43/getting-started/uses/). Примеры назначения, не статистика доли рынка. |
| Краткий исторический контекст | [Спецификация AMQP 0-9-1 от 2008 года](https://www.rabbitmq.com/resources/specs/amqp0-9-1.pdf) и [работа авторов Kafka для NetDB 2011](https://notes.stephenholiday.com/Kafka.pdf). |
| Transactional outbox как решение проблемы двух записей | [AWS Prescriptive Guidance](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html). Повторная публикация всё ещё возможна. |
| Описание адресов каналов, сообщений, операций, заголовков и корреляции | [AsyncAPI Specification 3.0.0](https://www.asyncapi.com/docs/reference/specification/v3.0.0). Это формат описания контракта. |
| Версии схем и политика совместимости | [Confluent Schema Registry Concepts](https://docs.confluent.io/platform/current/schema-registry/fundamentals/index.html). Реестр схем в этой архитектуре отдельный компонент. |
| Kafka в требованиях к системным аналитикам | [Объявление МТС Банка](https://career.habr.com/vacancies/1000167342). Иллюстрирует требование работодателя. Частота вопросов на интервью и охват всех проектов из него не следуют. |

Вкладка «Документация» проверена до написания. Строки про интеграционный обзор и чек-лист закреплены за другими уроками. В этом пакете чек-лист и контракт остаются учебными материалами.
