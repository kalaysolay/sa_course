import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const dir = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(dir, '../../..');
const assessment = JSON.parse(fs.readFileSync(path.join(dir, 'draft.json'), 'utf8'));
const brief = JSON.parse(fs.readFileSync(path.join(dir, '../01-brief/lesson-brief-final.json'), 'utf8'));

const table = [
  '| request_id | status | risk_score |',
  '| --- | --- | --- |',
  ...assessment.dataContext.rows.map(row => `| ${row.request_id} | ${row.status} | ${row.risk_score ?? 'NULL'} |`)
].join('\n');
const context = [
  'Все задания используют одну учебную таблицу `compliance_requests`. В ней `request_id` — номер заявки, `status` — текстовый код состояния (`new` — новая, `review` — на рассмотрении, `done` — завершённая), `risk_score` — числовая оценка риска. `NULL` означает отсутствие известной оценки.',
  table,
  assessment.dataContext.note
].join('\n\n');
const outcomes = Object.fromEntries(brief.learningOutcomes.map(outcome => [outcome.id, outcome.description]));
const titles = {
  Q1: 'Роли частей запроса', Q2: 'Прочитать результат', Q3: 'Заявки на рассмотрении',
  Q4: 'Проверить границу', Q5: 'Сравнить операторы', Q6: 'Найти пропуски',
  Q7: 'Исправить SQL', Q8: 'Разобраться с пустым результатом', Q9: 'Уточнить правило очереди'
};
const responseFormat = {
  Q1: 'Ответ: краткое объяснение ролей и влияния на исходные данные.',
  Q2: 'Ответ: столбцы результата, набор ID и объяснение двух особенностей запроса.',
  Q3: 'Ответ: полный запрос и ожидаемый набор ID.',
  Q4: 'Ответ: исправленный запрос, два набора ID и объяснение граничной проверки.',
  Q5: 'Ответ: четыре набора ID и объяснение поведения NULL.',
  Q6: 'Ответ: два отдельных запроса, их результаты и объяснение про 0 и NULL.',
  Q7: 'Ответ: три причины ошибки, исправленный запрос и ожидаемые ID.',
  Q8: 'Ответ: оценка предложения и конкретные шаги проверки.',
  Q9: 'Ответ: сообщение владельцу процесса, действие при отсутствии ответа, затем запрос для подтверждённого условия и ожидаемые ID.'
};
function formatSql(text) {
  return text.replace(/SELECT (?=[^;]*\bFROM\b)[^;]+;/g, query => {
    const readableQuery = query.replace(/ FROM /g, '\nFROM ').replace(/ WHERE /g, '\nWHERE ');
    return `\n\n\`\`\`sql\n${readableQuery}\n\`\`\`\n\n`;
  }).replace(/ +\n/g, '\n').replace(/\n\n +/g, '\n\n').trim();
}
const exercises = [
  '# Практика 55. WHERE',
  assessment.instructions,
  'Сначала решите задания самостоятельно. Затем откройте [ответы с объяснениями](answers.md). Наборы ID можно перечислять в любом порядке: запросы не задают сортировку.',
  '## Учебные данные', context,
  ...assessment.items.flatMap(item => [
    `## ${item.id}. ${titles[item.id]}`,
    formatSql(item.question), responseFormat[item.id]
  ]),
  '## Проверка перед ответами',
  '- Для каждого SQL-задания записан ожидаемый состав строк, а не только запрос.\n- На границе условия проверено само пороговое значение.\n- NULL не подменён нулём.\n- Причины ошибок объяснены словами.\n- Предположение о бизнес-правиле отделено от подтверждённого требования.',
  '## Карта учебных целей',
  '| Цель | Что проверяем | Задания |\n| --- | --- | --- |\n' + Object.entries(assessment.coverage).map(([id, items]) => `| ${id} | ${outcomes[id]} | ${items.join(', ')} |`).join('\n')
].join('\n\n') + '\n';

const answers = [
  '# Ответы к практике 55. WHERE',
  'Сверяйте не только SQL и идентификаторы, но и ход рассуждения. Регистр SQL-ключевых слов, переносы строк и порядок перечисления ID не оцениваются. Для этих задач запросы рассчитаны на PostgreSQL.',
  '## Учебные данные', context,
  ...assessment.items.flatMap(item => [
    `## ${item.id}. ${titles[item.id]}`,
    formatSql(item.expectedResult),
    item.explanation,
    ...(item.id === 'Q9' ? [
      'Возможное сообщение: «Подтвердите правило очереди: оценка от 70 включительно или строго выше 70? Для заявок с оценками 69, 70 и 71 отметьте, какие должны попасть в очередь. Как поступаем с заявкой, у которой оценка неизвестна (NULL)?» Пока ответа нет, вопрос остаётся открытым; обсуждаемый вариант помечается как предположение.'
    ] : []),
    '**Критерии самопроверки:**\n\n' + item.acceptanceCriteria.map(criterion => `- ${criterion}`).join('\n'),
    `Учебные цели: ${item.learningOutcomes.join(', ')}.`
  ]),
  '## Карта покрытия',
  '| Учебная цель | Задания |\n| --- | --- |\n' + Object.entries(assessment.coverage).map(([id, items]) => `| ${id} | ${items.join(', ')} |`).join('\n'),
  'Если состав строк не совпал, вернитесь к исходным данным и проверьте условие для каждой строки. Если потерялась только оценка 70, проверьте включённость границы. Если не найдены пропуски, проверьте, используется ли IS NULL.'
].join('\n\n') + '\n';

validateBySchemaName(root, 'assessment.schema.json', assessment);
const review = deterministicAssessmentReview(brief, assessment);
assert.equal(review.verdict, 'APPROVED');
assert.equal(assessment.items.length, 9);
assert.equal(new Set(assessment.items.map(item => item.id)).size, 9);
assert.deepEqual(review.coverage, assessment.coverage);
for (const item of assessment.items) {
  assert.ok(item.question && item.expectedResult && item.explanation);
  assert.ok(item.acceptanceCriteria.length > 0);
}

// Проверяем только переносимые сравнения и NULL; диалектные ошибки PostgreSQL в Q7 здесь не исполняем.
const db = new DatabaseSync(':memory:');
db.exec('CREATE TABLE compliance_requests (request_id INTEGER, status TEXT, risk_score INTEGER);');
const insert = db.prepare('INSERT INTO compliance_requests VALUES (?, ?, ?);');
for (const row of assessment.dataContext.rows) insert.run(row.request_id, row.status, row.risk_score);
const sqlChecks = [];
for (const item of assessment.items) {
  const cases = item.cases ?? (item.solutionSql ? [{sql: item.solutionSql, expectedIds: item.expectedIds}] : []);
  for (const test of cases) {
    const actual = db.prepare(test.sql).all().map(row => row.request_id).sort((a, b) => a - b);
    assert.deepEqual(actual, [...test.expectedIds].sort((a, b) => a - b), item.id);
    sqlChecks.push({item: item.id, sql: test.sql, expectedIds: test.expectedIds, actualIds: actual, status: 'PASS'});
  }
}
db.close();
for (const [name, content] of [['exercises.md', exercises], ['answers.md', answers]]) {
  assert.equal((content.match(/^```/gm) ?? []).length % 2, 0, name);
  fs.writeFileSync(path.join(dir, name), content, 'utf8');
}
fs.writeFileSync(path.join(dir, 'self-check.json'), JSON.stringify({schema: 'PASS', itemCount: 9, review, sqlCheckEngine: 'Node node:sqlite, portable SELECT comparisons/NULL only', sqlChecks}, null, 2) + '\n', 'utf8');
console.log(JSON.stringify({schema: 'PASS', verdict: review.verdict, items: 9, coverage: review.coverage, sqlChecks: sqlChecks.length, exercisesChars: exercises.length, answersChars: answers.length}));
