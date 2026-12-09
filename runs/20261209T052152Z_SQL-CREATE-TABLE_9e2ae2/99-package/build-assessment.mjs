import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const run = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const sql = text => '```sql\n' + text + '\n```';
const ddl = `CREATE TABLE public.compliance_gift_reviews_l72 (
    gift_id integer,
    employee_code varchar(12),
    reviewed_on date,
    requires_follow_up boolean,
    gift_amount numeric(10,2),
    review_note text
);`;
const insert = `INSERT INTO public.compliance_gift_reviews_l72 (
    gift_id, employee_code, reviewed_on,
    requires_follow_up, gift_amount, review_note
)
VALUES (
    1, '000045', '2026-12-09',
    true, 25000.50, 'Нужно уточнить дарителя'
);`;
const select = `SELECT gift_id, employee_code, reviewed_on,
       requires_follow_up, gift_amount, review_note
FROM public.compliance_gift_reviews_l72;`;
const metadata = `SELECT ordinal_position, column_name, data_type,
       character_maximum_length, numeric_precision, numeric_scale
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name = 'compliance_gift_reviews_l72'
ORDER BY ordinal_position;`;
const items = [
  {
    id: 'L72-01', type: 'short_answer', learningOutcomes: ['LO-01'], title: 'Структура и строки',
    question: 'В учебной базе успешно выполнен CREATE TABLE с шестью колонками, но INSERT ещё не запускали. Что вернёт SELECT из этой таблицы: ошибку отсутствующего объекта, 0 строк или 6 строк? Объясните ответ и назовите действия INSERT, UPDATE и DELETE.',
    expectedResult: 'SELECT вернёт 0 строк. CREATE TABLE создал структуру; INSERT добавляет строки, UPDATE изменяет существующие строки, DELETE удаляет строки.',
    explanation: 'Шесть колонок — шесть свойств записи, а не шесть записей. Пустая таблица существует и доступна для чтения.',
    criteria: ['Выбраны 0 строк без ошибки отсутствующего объекта.', 'Колонки отличены от строк.', 'Верно объяснены все три DML-команды.']
  },
  {
    id: 'L72-02', type: 'code_reading', learningOutcomes: ['LO-02'], title: 'Чтение определения',
    question: 'Прочитайте определение и назовите схему, имя таблицы, число колонок и тип каждой. Гарантирует ли одно имя check_id уникальность или автоматическую выдачу номера?\n\n' + sql(`CREATE TABLE public.compliance_notes_l72 (\n    check_id integer,\n    analyst_note text\n);`),
    expectedResult: 'Схема public; таблица compliance_notes_l72; две колонки: check_id integer и analyst_note text. Имя check_id не задаёт ни уникальность, ни автонумерацию.',
    explanation: 'Точка отделяет схему от имени объекта. Тип определяет вид значения. Имя колонки не создаёт дополнительных правил; их синтаксис будет в следующем уроке.',
    criteria: ['Названы схема и таблица.', 'Правильно указаны две пары имя–тип.', 'Нет вывода об уникальности или автонумерации из имени.']
  },
  {
    id: 'L72-03', type: 'type_selection', learningOutcomes: ['LO-03'], title: 'Тип по смыслу данных',
    question: 'Для каждого поля результата проверки декларации сотрудника выберите тип из integer, varchar(n), text, date, boolean, numeric(p,s) и объясните выбор: целый учебный номер; табельный код сотрудника до 20 символов с ведущими нулями; свободное пояснение без согласованного ограничения длины; календарный день без времени; признак «риск отмечен»; точная оценка с тремя цифрами до точки и двумя после неё.',
    expectedResult: 'Номер — integer; код — varchar(20); пояснение — text; день — date; признак — boolean; оценка — numeric(5,2).',
    explanation: 'Код не является величиной для вычислений: строковый тип сохраняет ведущие нули. Для numeric общее число цифр равно 3 + 2 = 5. Тип boolean не делает поле обязательным: NULL и false различаются.',
    criteria: ['Все шесть типов сопоставлены полям.', 'Объяснено сохранение ведущих нулей.', 'Точность numeric вычислена как общее число цифр.', 'Выбор связан со смыслом и требованиями, а не только с внешним видом значения.']
  },
  {
    id: 'L72-04', type: 'prediction', learningOutcomes: ['LO-03'], title: 'Вместимость numeric',
    question: 'Колонка имеет тип numeric(5,2), дополнительных правил нет. Что произойдёт при отдельной записи каждого значения: 125.50, 1250.50, 12.345, -12.50? Укажите, будет ли значение принято, отклонено или округлено. Гарантирует ли этот тип диапазон от 0 до 100?',
    expectedResult: '125.50 принято; 1250.50 отклонено из-за переполнения; 12.345 округлено до 12.35; -12.50 принято. Диапазон 0–100 типом не задан.',
    explanation: 'У numeric(5,2) три цифры остаются для целой части. PostgreSQL сначала округляет к масштабу, а затем проверяет вместимость. Минус не считается цифрой точности. Отрицательные значения не запрещены одним объявлением numeric.',
    criteria: ['Правильно предсказаны все четыре исхода.', 'Пояснены precision 5 и scale 2.', 'Техническая вместимость отделена от бизнес-диапазона.']
  },
  {
    id: 'L72-05', type: 'code_correction', learningOutcomes: ['LO-02', 'LO-04'], title: 'Исправление определения',
    question: 'Это ошибочный фрагмент для анализа, запускать его не требуется. Найдите пропущенные элементы и лишний знак. Перепишите команду так, чтобы номер был целым, табельный код сотрудника хранил до 20 символов, а пояснение имело тип text.\n\n' + sql(`CREATE TABLE public.compliance_drafts_l72 (\n    check_id integer\n    employee_code varchar(20),\n    analyst_note,\n);`),
    expectedResult: sql(`CREATE TABLE public.compliance_drafts_l72 (\n    check_id integer,\n    employee_code varchar(20),\n    analyst_note text\n);`),
    explanation: 'После первой колонки нужна запятая, у analyst_note отсутствует тип, а после последней колонки запятая лишняя. Исправленная команда только создаёт структуру.',
    criteria: ['Добавлена запятая между первой и второй колонками.', 'Пояснению задан тип text.', 'Удалена запятая перед закрывающей скобкой.', 'Сохранены имена, схема и остальные типы.']
  },
  {
    id: 'L72-06', type: 'project_case', learningOutcomes: ['LO-01', 'LO-02', 'LO-03'], title: 'Таблица проверок подарков Compliance',
    question: 'Самостоятельно создайте учебную public.compliance_gift_reviews_l72. Одна строка — один результат рассмотрения подарка. Нужны шесть колонок в указанном порядке: gift_id — целый номер, заданный вручную; employee_code — код сотрудника до 12 символов с ведущими нулями; reviewed_on — календарный день; requires_follow_up — логический признак необходимости уточнения; gift_amount — точная сумма с восемью цифрами до точки и двумя после неё; review_note — свободное пояснение без согласованного ограничения длины. Добавлять ограничения и автонумерацию не нужно. После CREATE прочитайте таблицу и зафиксируйте число строк.',
    expectedResult: sql(ddl) + '\n\n' + sql(select) + '\n\nОжидается 0 строк.',
    explanation: 'Сумме с восемью целыми и двумя дробными цифрами соответствует numeric(10,2). Успешное создание не добавляет записи. Это учебный пример, а не изменение канонической модели проекта.',
    criteria: ['Созданы ровно шесть колонок в заданном порядке и с заданными именами.', 'Типы соответствуют требованиям, включая varchar(12) и numeric(10,2).', 'Код сотрудника хранится строкой.', 'Самостоятельный SELECT выполнен сразу после CREATE и вернул 0 строк.', 'Решение не требует существующих таблиц курса.']
  },
  {
    id: 'L72-07', type: 'sql_practice', learningOutcomes: ['LO-01', 'LO-02'], title: 'Первая запись',
    question: 'Используйте пустую таблицу из задания L72-06. Однократно добавьте результат: gift_id = 1, employee_code = 000045, reviewed_on = 2026-12-09, requires_follow_up = true, gift_amount = 25000.50, review_note = «Нужно уточнить дарителя». В INSERT перечислите колонки явно. Прочитайте результат и объясните, почему код должен сохраниться с нулями.',
    expectedResult: sql(insert) + '\n\n' + sql(select) + '\n\nОдна строка: 1; 000045; 2026-12-09; true; 25000.50; Нужно уточнить дарителя.',
    explanation: 'Код и пояснение передаются как строковые значения в одинарных кавычках. Код сохраняет нули благодаря строковому типу и строковому значению. Дата в ISO-форме преобразуется к date. Строку создал INSERT; определение колонок не изменилось.',
    criteria: ['Перечень колонок и значения сопоставлены в одинаковом порядке.', 'Код, дата и пояснение записаны в одинарных кавычках.', 'После одной вставки получена ровно одна строка.', 'Код прочитан как 000045; объяснена роль строкового типа.']
  },
  {
    id: 'L72-08', type: 'sql_verification', learningOutcomes: ['LO-04'], title: 'Проверка определения',
    question: 'Для таблицы из L72-06 напишите запрос к information_schema.columns: выведите порядок, имена, типы, предельную длину строки, точность и масштаб числа. Отберите нужную схему и таблицу, сохраните порядок колонок. Назовите ожидаемые значения для employee_code и gift_amount. Почему запрос вернёт шесть строк и до, и после вставки из L72-07?',
    expectedResult: sql(metadata) + '\n\nШесть описаний колонок. У employee_code: data_type = character varying, character_maximum_length = 12. У gift_amount: data_type = numeric, numeric_precision = 10, numeric_scale = 2.',
    explanation: 'Служебное представление описывает колонки. Его шесть строк не являются шестью результатами рассмотрения подарка. Фильтр по схеме и таблице выбирает конкретный объект; ordinal_position возвращает порядок определения.',
    criteria: ['Указаны фильтры table_schema и table_name.', 'Есть ORDER BY ordinal_position.', 'Проверены длина 12 и precision/scale 10/2.', 'Количество описаний колонок не спутано с количеством записей.']
  },
  {
    id: 'L72-09', type: 'scenario_analysis', learningOutcomes: ['LO-04'], title: 'Пропуск создания не равен проверке',
    question: 'Таблица из L72-06 уже существует. Коллега выполняет показанную команду и говорит: «Ошибки нет, значит, таблица теперь состоит из одной текстовой колонки». Прав ли он? Какова реальная структура после команды и чем её проверить? Что изменится, если убрать IF NOT EXISTS?\n\n' + sql(`CREATE TABLE IF NOT EXISTS public.compliance_gift_reviews_l72 (\n    gift_id text\n);`),
    expectedResult: 'Коллега неправ. При существующем объекте создание пропущено с уведомлением: останутся прежние шесть колонок, gift_id останется integer. Структуру проверяем запросом к information_schema.columns, например из L72-08. Без IF NOT EXISTS повторное CREATE завершится ошибкой существующего объекта.',
    explanation: 'IF NOT EXISTS подавляет ошибку повторного создания, но не сравнивает и не обновляет определение. Отсутствие ошибки не доказывает соответствие структуры новому фрагменту.',
    criteria: ['Сохранены шесть исходных колонок и integer у gift_id.', 'Смысл IF NOT EXISTS объяснён как пропуск создания.', 'Предложена явная проверка метаданных.', 'Обычный повторный CREATE распознан как ошибка.']
  }
];
const assessment = {
  topicId: 'SQL-CREATE-TABLE', title: 'Практика 72. CREATE TABLE',
  environment: 'PostgreSQL 18; отдельная учебная база и право CREATE в public. Начать со свободного имени таблицы; ничего удалять не требуется.',
  instructions: 'L72-01–05 и L72-09 допускают письменный разбор. L72-06 выполняется первым из практических заданий, L72-07 и L72-08 используют его таблицу. Если имя занято, выберите свободное и одинаково замените его во всех запросах. Не запускайте ошибочные фрагменты вместе с рабочими решениями.',
  items,
  coverage: Object.fromEntries(['LO-01','LO-02','LO-03','LO-04'].map(lo => [lo, items.filter(i => i.learningOutcomes.includes(lo)).map(i => i.id)]))
};
const header = '# Практика 72. CREATE TABLE\n\n' + assessment.environment + '\n\n' + assessment.instructions + '\n\nВсе действия выполняются на учебных данных Compliance. Каноническая документация проекта не меняется.\n\n';
const tasks = items.map(i => `## ${i.id}. ${i.title}\n\n${i.question}\n\n**Критерии готовности:**\n\n${i.criteria.map(c => '- [ ] ' + c).join('\n')}\n`).join('\n');
const answers = '# Ответы к практике 72. CREATE TABLE\n\nРешения L72-06–08 образуют последовательность: создание → чтение пустой таблицы → одна вставка → чтение данных и метаданных. Каждый CREATE выполняйте один раз с новым свободным именем.\n\n' + items.map(i => `## ${i.id}. ${i.title}\n\n${i.expectedResult}\n\n${i.explanation}\n\n**Проверка ответа:**\n\n${i.criteria.map(c => '- ' + c).join('\n')}\n`).join('\n') + '\n## Допустимые варианты\n\nПробелы, переносы строк, регистр SQL-ключевых слов и форма отображения boolean клиентом не влияют на оценку. Полные синонимы типов PostgreSQL допустимы: character varying вместо varchar, decimal вместо numeric. Для заданий с заданными именами и границами длины/точности сохраните именно эти требования: text вместо varchar(12) не выражает предел 12, а integer вместо строкового кода теряет его представление с нулями. Дополнительные ограничения здесь не требуются и отдельно не оцениваются.\n\n## Карта покрытия\n\n| Результат обучения | Задания |\n|---|---|\n' + Object.entries(assessment.coverage).map(([lo,ids]) => `| ${lo} | ${ids.join(', ')} |`).join('\n') + '\n';
await fs.mkdir(path.join(run,'04-assessment'),{recursive:true});
await fs.writeFile(path.join(run,'04-assessment/draft.json'),JSON.stringify(assessment,null,2)+'\n','utf8');
await fs.writeFile(path.join(run,'04-assessment/exercises.md'),header+tasks,'utf8');
await fs.writeFile(path.join(run,'04-assessment/answers.md'),answers,'utf8');
await fs.mkdir(path.join(run,'05-project'),{recursive:true});
await fs.writeFile(path.join(run,'05-project/task.md'),'# Практика по проекту Compliance\n\nВ заданиях L72-06–08 создаётся учебная таблица результатов рассмотрения подарков: структура, первая запись и проверка метаданных. Условия находятся в [практике урока](../exercises.md), пояснения и SQL-решения — в [ответах](../answers.md).\n\nЭто пример внутри пакета урока. Отдельный канонический артефакт не требуется; документация в project/compliance не создаётся и не изменяется.\n','utf8');
console.log(JSON.stringify({items:items.length,coverage:assessment.coverage}));
