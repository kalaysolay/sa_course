import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';

const here = path.dirname(fileURLToPath(import.meta.url));
const fixture = [
  [601, 'KZ', 'OPEN'], [602, 'KZ', 'OPEN'], [603, 'KZ', 'CLOSED'],
  [604, 'RU', 'OPEN'], [605, 'RU', 'CLOSED'], [606, 'UZ', 'OPEN'],
  [607, 'UZ', 'CLOSED'], [608, null, 'OPEN'], [609, null, 'OPEN']
];
const assessment = {
  topicId: 'SQL-DISTINCT',
  title: 'Практика 62. Уникальные строки',
  fixture: {
    table: 'compliance_requests',
    columns: ['request_id', 'country', 'status'],
    rows: fixture,
    description: 'Учебный реестр обращений сотрудников в комплаенс. Одна строка — отдельное обращение; request_id уникален. country — код страны (KZ — Казахстан, RU — Россия, UZ — Узбекистан); NULL означает отсутствие страны, а не текст. OPEN — открытое обращение, CLOSED — закрытое. Во время решения данные не меняются.'
  },
  items: [
    {
      id: 'D62-01', type: 'single_choice', learningOutcomes: ['LO1'],
      title: 'Что меняет DISTINCT',
      question: 'Выполнен запрос SELECT DISTINCT country FROM compliance_requests;. Выберите одно верное утверждение и объясните выбор.',
      options: [
        {id: 'A', text: 'В таблице удалятся обращения, у которых совпадает страна.'},
        {id: 'B', text: 'В результате останется по одной строке для каждого выбранного значения страны; исходные обращения сохранятся.'},
        {id: 'C', text: 'Запрос выберет одно конкретное обращение из каждой страны и вернёт его идентификатор.'},
        {id: 'D', text: 'Запрос автоматически исключит NULL и отсортирует страны.'}
      ],
      correct: ['B'],
      expectedResult: 'Верно B. Результат содержит 4 строки, исходная таблица — по-прежнему 9 обращений.',
      explanation: 'В SELECT выбран только country. DISTINCT устраняет повторы выходных строк и не изменяет таблицу. Он не добавляет request_id, не исключает NULL и не гарантирует порядок.',
      criteria: ['Выбран вариант B.', 'Указано различие между результатом чтения и исходной таблицей.']
    },
    {
      id: 'D62-02', type: 'predict_result', learningOutcomes: ['LO2'],
      title: 'Все встречавшиеся страны',
      question: 'Перечислите строки результата и их количество. Можно ли по запросу определить, какая строка будет первой?',
      sql: 'SELECT DISTINCT country\nFROM compliance_requests;',
      expectedRows: [['KZ'], ['RU'], ['UZ'], [null]],
      ordered: false,
      expectedResult: '4 строки: KZ, RU, UZ и NULL, в любом порядке. Первая строка запросом не определена.',
      explanation: 'Повторяющиеся значения каждой страны сворачиваются в одну строку. Два NULL также дают одну строку для DISTINCT. ORDER BY отсутствует, поэтому порядок не задан.',
      criteria: ['Названы все 4 строки, включая один NULL.', 'Не заявлена гарантия порядка.']
    },
    {
      id: 'D62-03', type: 'sql_write', learningOutcomes: ['LO2', 'LO4'],
      title: 'Полный список известных стран',
      question: 'Напишите запрос для полного списка встречавшихся стран: без повторов, без пропусков, по возрастанию кода. Учитывайте обращения любого статуса. Укажите точный результат.',
      answerSql: 'SELECT DISTINCT country\nFROM compliance_requests\nWHERE country IS NOT NULL\nORDER BY country ASC;',
      expectedRows: [['KZ'], ['RU'], ['UZ']], ordered: true,
      expectedResult: '3 строки в порядке KZ, RU, UZ.',
      explanation: 'WHERE исключает обращения без страны, SELECT оставляет одно нужное поле, DISTINCT устраняет повторы, ORDER BY задаёт порядок. LIMIT не нужен: список должен быть полным.',
      criteria: ['Выводится только country и используется DISTINCT.', 'Пропуски исключены через IS NOT NULL.', 'Есть сортировка по country ASC и нет ограничения полного списка.', 'Получены KZ, RU, UZ в указанном порядке.']
    },
    {
      id: 'D62-04', type: 'predict_result', learningOutcomes: ['LO3'],
      title: 'Уникальность пары',
      question: 'Перечислите строки результата. Почему страна KZ может повториться, хотя указан DISTINCT?',
      sql: "SELECT DISTINCT country, status\nFROM compliance_requests\nWHERE country = 'KZ'\nORDER BY country ASC, status ASC;",
      expectedRows: [['KZ', 'CLOSED'], ['KZ', 'OPEN']], ordered: true,
      expectedResult: '2 строки в порядке (KZ, CLOSED), (KZ, OPEN).',
      explanation: 'Обращения 601 и 602 дают одну одинаковую пару KZ, OPEN. Обращение 603 даёт другую пару — KZ, CLOSED. DISTINCT сравнивает всю выбранную строку, поэтому обе пары нужны.',
      criteria: ['Указаны ровно две пары в заданном порядке.', 'Объяснено сравнение обоих выбранных полей, а не только страны.']
    },
    {
      id: 'D62-05', type: 'code_review', learningOutcomes: ['LO3', 'LO5'],
      title: 'Лишний идентификатор',
      question: 'Аналитик хотел получить список стран без повторов и написал запрос ниже. Сколько строк он получит? Почему KZ останется несколько раз? Исправьте запрос так, чтобы получить все встречавшиеся значения страны без повторов, включая NULL. Порядок не требуется.',
      sql: 'SELECT DISTINCT request_id, country\nFROM compliance_requests\nORDER BY request_id;',
      answerSql: 'SELECT DISTINCT country\nFROM compliance_requests;',
      expectedRows: [['KZ'], ['RU'], ['UZ'], [null]], ordered: false,
      diagnosticSql: 'SELECT DISTINCT request_id, country FROM compliance_requests ORDER BY request_id;',
      diagnosticRows: fixture.map(([id, country]) => [id, country]),
      expectedResult: 'Исходный запрос вернёт 9 разных пар. Исправленный — 4 строки: KZ, RU, UZ, NULL, без гарантии порядка.',
      explanation: 'У каждого обращения свой request_id, поэтому одинаковых пар request_id, country нет. Для бизнес-вопроса нужна одна страна на строку, значит ID следует убрать. После его удаления убираем и ORDER BY request_id: в PostgreSQL выражение сортировки SELECT DISTINCT должно присутствовать в выводе.',
      criteria: ['Для исходного запроса указано 9 строк и объяснена роль уникального ID.', 'Исправленный запрос выводит только DISTINCT country.', 'В исправлении отсутствует ORDER BY request_id.', 'NULL сохранён; без ORDER BY порядок не обещается.']
    },
    {
      id: 'D62-06', type: 'compare_queries', learningOutcomes: ['LO2'],
      title: 'Два способа искать пропуск',
      question: 'Для каждого запроса укажите точный результат. Какой из них правильно ищет отсутствующее значение страны? Почему правило DISTINCT для NULL не делает условие country = NULL правильным?',
      variants: [
        {label: 'А', sql: 'SELECT DISTINCT country\nFROM compliance_requests\nWHERE country = NULL;', expectedRows: []},
        {label: 'Б', sql: 'SELECT DISTINCT country\nFROM compliance_requests\nWHERE country IS NULL;', expectedRows: [[null]]}
      ],
      expectedResult: 'А: 0 строк. Б: 1 строка с NULL; правильная проверка пропуска — IS NULL.',
      explanation: 'WHERE оставляет только строки, для которых условие истинно. Сравнение с NULL через = не становится истинным и не отбирает обращения. IS NULL отбирает 608 и 609, после чего DISTINCT сворачивает их два отсутствующих значения в одну выходную строку. Правила WHERE и устранения повторов различаются.',
      criteria: ['Для А указан пустой результат, для Б — один NULL.', 'Различены проверка пропуска через IS NULL и сравнение строк при DISTINCT.']
    },
    {
      id: 'D62-07', type: 'predict_result', learningOutcomes: ['LO4'],
      title: 'Когда срабатывает LIMIT',
      question: 'Укажите точный результат и разберите логические шаги: какие обращения пройдут WHERE, сколько значений останется после выбора country и после DISTINCT, что сделают ORDER BY и LIMIT. Означает ли отсутствие UZ, что открытых обращений по этой стране нет?',
      sql: "SELECT DISTINCT country\nFROM compliance_requests\nWHERE status = 'OPEN'\n  AND country IS NOT NULL\nORDER BY country ASC\nLIMIT 2;",
      expectedRows: [['KZ'], ['RU']], ordered: true,
      expectedResult: 'KZ, затем RU. WHERE оставит 601, 602, 604, 606; выбранные значения — KZ, KZ, RU, UZ; после DISTINCT — 3 страны; после сортировки — KZ, RU, UZ; после LIMIT — 2 строки.',
      explanation: 'LIMIT ограничивает уже уникальный результат, а не первые два исходных обращения. UZ присутствует среди подходящих стран, но занимает третью позицию и не входит в выдачу. Это логическая модель результата, не физический план СУБД.',
      criteria: ['Результат указан как KZ, RU в этом порядке.', 'Приведена последовательность 4 обращения → 4 значения → 3 страны → сортировка → 2 строки.', 'UZ не объявлена отсутствующей в исходных подходящих данных.', 'Порядок назван логическим, а не физическим планом.']
    },
    {
      id: 'D62-08', type: 'short_answer', learningOutcomes: ['LO1', 'LO3', 'LO5'],
      title: 'Повтор и ошибка данных',
      question: 'Руководитель заметил обращения 601 и 602 с одинаковыми country и status и предложил «почистить дубли» запросом SELECT DISTINCT * FROM compliance_requests;. Сколько строк вернёт этот запрос на наших данных? Удалит ли он обращения? Можно ли по совпадению страны и статуса решить, что это одно реальное обращение? Назовите следующий вопрос аналитика.',
      checkSql: 'SELECT DISTINCT * FROM compliance_requests;',
      expectedRowCount: 9,
      expectedResult: 'Запрос вернёт 9 строк и ничего не удалит. Совпадение страны и статуса не доказывает дублирование реального обращения. Следует уточнить бизнес-правило, по которому обращения считаются одним и тем же случаем, и проверить причину повторной регистрации.',
      explanation: 'Звёздочка включает уникальный request_id, поэтому полные строки различаются. Удаление из выбранного результата нескольких одинаковых значений тоже не исправляет исходные записи. Сначала нужно установить, являются ли похожие записи разными обращениями или повторной регистрацией одного обращения.',
      criteria: ['Указаны 9 строк и отсутствие изменения исходной таблицы.', 'Разъяснено влияние request_id в SELECT DISTINCT *.', 'Похожие значения не приравнены автоматически к одной бизнес-сущности.', 'Предложено уточнить правило идентификации обращения или причину повторной регистрации.']
    },
    {
      id: 'D62-09', type: 'project_case', learningOutcomes: ['LO2', 'LO4', 'LO5'],
      title: 'Фильтр для рабочего списка Compliance',
      question: 'Для рабочего списка комплаенс-офицера нужен полный список кодов стран, по которым есть хотя бы одно открытое обращение. Каждая страна показывается один раз, обращения без страны не учитываются, коды идут по возрастанию. Напишите SQL и точный результат на исходных данных. Объясните, что означает одна строка выдачи и почему в неё не следует добавлять request_id или status. Достаточно ли LIMIT 2 для этой задачи? Сформулируйте два примера проверок результата. Создавать канонический документ проекта не требуется.',
      answerSql: "SELECT DISTINCT country\nFROM compliance_requests\nWHERE status = 'OPEN'\n  AND country IS NOT NULL\nORDER BY country ASC;",
      expectedRows: [['KZ'], ['RU'], ['UZ']], ordered: true,
      expectedResult: 'Полный результат: KZ, RU, UZ в этом порядке. Одна строка — одно встречавшееся известное значение страны среди открытых обращений. LIMIT 2 применять нельзя: он исключит нужный UZ.',
      explanation: 'Фильтр определяет обращения, из которых получаем страны, а список SELECT определяет единицу результата. ID превращает строки в разные пары и сохраняет повторы стран. status нужен в WHERE; в этой выборке он всюду OPEN, поэтому добавление его в вывод не увеличило бы число строк, но вернуло бы лишнее поле вопреки требованию «список кодов». Проверки: KZ появляется один раз, хотя открытых обращений с KZ два; пропуски не появляются; UZ присутствует в полном списке; порядок KZ, RU, UZ соблюдён. Достаточно любых двух содержательных проверок.',
      criteria: ['SQL выводит только DISTINCT country.', "Есть status = 'OPEN' и country IS NOT NULL в WHERE.", 'Есть ORDER BY country ASC; LIMIT, обрезающего полный список, нет.', 'Приведены ровно KZ, RU, UZ в заданном порядке.', 'Правильно названа единица строки и различено влияние ID и лишнего status.', 'Предложены минимум две наблюдаемые проверки результата.']
    }
  ]
};

// Проверяем воспроизводимость ответов на общем учебном наборе.
// SQLite подтверждает строки результатов, но не заменяет проверку правил PostgreSQL.
const db = new DatabaseSync(':memory:');
db.exec('CREATE TABLE compliance_requests (request_id INTEGER PRIMARY KEY, country TEXT, status TEXT NOT NULL)');
const insert = db.prepare('INSERT INTO compliance_requests VALUES (?, ?, ?)');
for (const row of fixture) insert.run(...row);
const sortRows = rows => rows.map(row => JSON.stringify(row)).sort();
const checks = [];
for (const item of assessment.items) {
  const sql = item.answerSql || item.sql;
  if (sql && item.expectedRows) {
    const rows = db.prepare(sql).all().map(row => Object.values(row));
    assert.deepEqual(item.ordered ? rows : sortRows(rows), item.ordered ? item.expectedRows : sortRows(item.expectedRows), item.id);
    checks.push({id: item.id, sql, result: rows, verdict: 'APPROVED'});
  }
  if (item.diagnosticSql) {
    const rows = db.prepare(item.diagnosticSql).all().map(row => Object.values(row));
    assert.deepEqual(rows, item.diagnosticRows, item.id + ' diagnostic');
    checks.push({id: item.id + '-diagnostic', sql: item.diagnosticSql, result: rows, verdict: 'APPROVED'});
  }
  for (const variant of item.variants || []) {
    const rows = db.prepare(variant.sql).all().map(row => Object.values(row));
    assert.deepEqual(rows, variant.expectedRows, item.id + variant.label);
    checks.push({id: item.id + '-' + variant.label, sql: variant.sql, result: rows, verdict: 'APPROVED'});
  }
  if (item.checkSql) {
    const rows = db.prepare(item.checkSql).all();
    assert.equal(rows.length, item.expectedRowCount, item.id);
    checks.push({id: item.id, sql: item.checkSql, resultRowCount: rows.length, verdict: 'APPROVED'});
  }
}
assert.equal(db.prepare('SELECT * FROM compliance_requests').all().length, 9);
db.close();

const brief = JSON.parse(fs.readFileSync(path.join(here, '../01-brief/lesson-brief-final.json'), 'utf8'));
assessment.coverage = Object.fromEntries(brief.learningOutcomes.map(lo => [lo.id, assessment.items.filter(item => item.learningOutcomes.includes(lo.id)).map(item => item.id)]));
assert.equal(assessment.items.length, 9);
assert.equal(new Set(assessment.items.map(item => item.id)).size, 9);
assert.ok(Object.values(assessment.coverage).every(items => items.length > 0));
assert.ok(assessment.items.some(item => item.type === 'project_case'));

const code = sql => '\n```sql\n' + sql + '\n```\n';
const fixtureTable = '| request_id | country | status |\n|---:|---|---|\n' + fixture.map(row => '| ' + row.map(value => value === null ? 'NULL' : value).join(' | ') + ' |').join('\n');
const exercises = [
  '# Практика 62. Уникальные строки', '',
  'Работаем с теми же учебными данными, что и в лекции. Примеры рассчитаны на PostgreSQL. Сначала предскажите результат самостоятельно, затем при возможности выполните запрос. Если ORDER BY нет, порядок строк в ответе не оценивается.', '',
  '## Исходные данные', '', assessment.fixture.description, '', fixtureTable, '',
  '## Задания', ''
];
const answers = [
  '# Ответы к практике 62. Уникальные строки', '',
  'Все ответы относятся к исходным девяти обращениям из практики. NULL в таблице означает отсутствие значения. Без ORDER BY допустим любой порядок строк.', ''
];
for (const item of assessment.items) {
  exercises.push(`### ${item.id}. ${item.title}`, '', item.question, '');
  if (item.sql) exercises.push(code(item.sql));
  if (item.options) exercises.push(...item.options.map(option => `- **${option.id}.** ${option.text}`), '');
  for (const variant of item.variants || []) exercises.push(`**Запрос ${variant.label}**`, code(variant.sql));
  exercises.push(`Цели: ${item.learningOutcomes.join(', ')}.`, '');
  answers.push(`## ${item.id}. ${item.title}`, '', item.expectedResult, '');
  if (item.answerSql) answers.push(code(item.answerSql));
  answers.push(item.explanation, '', '**Критерии самопроверки:**', '', ...item.criteria.map(criterion => `- ${criterion}`), '');
}
answers.push('## Покрытие целей урока', '', '| Цель | Что проверяем | Задания |', '|---|---|---|');
for (const lo of brief.learningOutcomes) answers.push(`| ${lo.id} | ${lo.description} | ${assessment.coverage[lo.id].join(', ')} |`);
answers.push('');

fs.writeFileSync(path.join(here, 'draft.json'), JSON.stringify(assessment, null, 2) + '\n');
fs.writeFileSync(path.join(here, 'exercises.md'), exercises.join('\n'));
fs.writeFileSync(path.join(here, 'answers.md'), answers.join('\n'));
fs.writeFileSync(path.join(here, 'sql-check.json'), JSON.stringify({verdict: 'APPROVED', engine: 'Node.js node:sqlite, in-memory database', limitation: 'Проверены строки ответов на SQLite. Это не запуск PostgreSQL; PostgreSQL-правила взяты из одобренной лекции.', checks, fixtureUnchanged: true, itemCount: 9, coverage: assessment.coverage}, null, 2) + '\n');
fs.mkdirSync(path.join(here, '../05-project'), {recursive: true});
fs.writeFileSync(path.join(here, '../05-project/task.md'), '# Практика на проекте Compliance\n\nОтдельный канонический артефакт проекта в этом уроке не требуется. Проектная практика — задание D62-09 в [упражнениях](../exercises.md); объяснения и критерии приведены в [ответах](../answers.md). Используется учебная модель данных.\n');
console.log(JSON.stringify({itemCount: 9, sqlChecks: checks.length, coverage: assessment.coverage, outputs: ['draft.json', 'exercises.md', 'answers.md', '../05-project/task.md']}));
