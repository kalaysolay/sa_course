import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';
import { validateBySchemaName } from '../../../src/validation.mjs';

// Исполняем каждый SQL-ответ независимо: подготовка, запросы, сверка результата и всех пяти строк.
const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(runDir, '../..');
const assessment = JSON.parse(await fs.readFile(path.join(runDir, '04-assessment/draft.json'), 'utf8'));
const brief = JSON.parse(await fs.readFile(path.join(runDir, '01-brief/lesson-brief-final.json'), 'utf8'));
validateBySchemaName(root, 'assessment.schema.json', assessment);
assert.equal(assessment.items.length, 9);
const review = deterministicAssessmentReview(brief, assessment);
assert.equal(review.verdict, 'APPROVED');
assert.deepEqual(review.coverage, assessment.coverage);
for (const item of assessment.items) {
  assert.ok(item.prompt && item.answer.explanation && item.answer.expectedResult);
  assert.ok(item.answer.criteria.length >= 3);
  assert.ok(item.learningOutcomes.length);
}
const lab = await fs.readFile(path.join(runDir, '03-lecture/assets/update-lab.sql'), 'utf8');
const db = new PGlite();
const state = async () => (await db.query('SELECT * FROM compliance_checks ORDER BY check_id')).rows;
const reset = async () => { await db.exec(lab); };
const ordered = rows => [...rows].sort((a, b) => a.check_id - b.check_id);
// В PGlite affectedRows может сохранять прежнее ненулевое значение при нескольких командах
// в одном exec. Исполняем команды отдельно, как последовательные действия SQL-клиента.
const executeStatements = async sql => {
  const results = [];
  for (const statement of sql.split(';').map(value => value.trim()).filter(Boolean)) {
    results.push(...await db.exec(statement + ';'));
  }
  return results;
};
await reset();
const initial = await state();
assert.deepEqual(initial, assessment.setup.initialState);
assert.ok(initial.every(row => typeof row.employee_name === 'string' && !Object.hasOwn(row, 'client_name')));
let executed = 0;
for (const item of assessment.items) {
  if (!item.answer.sql) continue;
  await reset();
  const expected = structuredClone(initial);
  const results = await executeStatements(item.answer.sql);
  executed++;
  if (item.id === 'Q2') {
    assert.deepEqual(results[0].rows, [{check_id:102,review_note:'Документ получен',status:'new',attempts:1}]);
    assert.equal(results[0].affectedRows, 1);
    expected[1].review_note = 'Документ получен';
  }
  if (item.id === 'Q3') {
    assert.deepEqual(results[0].rows, [{check_id:101,status:'in_review',assigned_to:'Алия',attempts:0,review_note:null}]);
    assert.equal(results[0].affectedRows, 1);
    assert.deepEqual(results[1].rows, []);
    assert.equal(results[1].affectedRows, 0);
    expected[0].status = 'in_review';
    expected[0].assigned_to = 'Алия';
  }
  if (item.id === 'Q4') {
    assert.deepEqual(results[0].rows, [{check_id:101,assigned_to:null,attempts:0},{check_id:102,assigned_to:null,attempts:1},{check_id:105,assigned_to:'Дана',attempts:0}]);
    assert.deepEqual(ordered(results[1].rows), [{check_id:101,assigned_to:'Алия',attempts:1},{check_id:102,assigned_to:'Алия',attempts:2},{check_id:105,assigned_to:'Алия',attempts:1}]);
    assert.equal(results[1].affectedRows, 3);
    for (const index of [0,1,4]) { expected[index].assigned_to = 'Алия'; expected[index].attempts++; }
  }
  if (item.id === 'Q5') {
    assert.deepEqual(results[0].rows, [{check_id:103,attempts:3}]);
    assert.deepEqual(results[1].rows, [{check_id:103,attempts:4}]);
    assert.equal(results[2].affectedRows, 1);
    assert.equal(results[3].affectedRows, 1);
    expected[2].attempts = 4;
  }
  if (item.id === 'Q6') {
    assert.deepEqual(results[0].rows, [{check_id:101,status:'closed'}]);
    assert.equal(results[0].affectedRows, 1);
    expected[0].status = 'closed';
  }
  if (item.id === 'Q7') {
    assert.deepEqual(results[0].rows, [{check_id:101},{check_id:102},{check_id:105}]);
    assert.deepEqual(ordered(results[1].rows), [{check_id:101,status:'new',assigned_to:'Алия'},{check_id:102,status:'new',assigned_to:'Алия'},{check_id:105,status:'new',assigned_to:'Алия'}]);
    assert.equal(results[1].affectedRows, 3);
    for (const index of [0,1,4]) expected[index].assigned_to = 'Алия';
  }
  if (item.id === 'Q8') {
    assert.deepEqual(results[0].rows, []);
    assert.equal(results[0].affectedRows, 0);
    assert.deepEqual(results[1].rows, []);
  }
  if (item.id === 'Q9') {
    const before = [{check_id:102,status:'new',assigned_to:null,attempts:1,review_note:'Не хватает документа'}];
    const inside = [{check_id:102,status:'in_review',assigned_to:'Дана',attempts:1,review_note:'Не хватает документа'}];
    assert.deepEqual(results[1].rows, before);
    assert.deepEqual(results[2].rows, inside);
    assert.equal(results[2].affectedRows, 1);
    assert.deepEqual(results[3].rows, inside);
    assert.deepEqual(results[5].rows, before);
  }
  assert.deepEqual(await state(), expected, `Полное состояние после ${item.id}`);
}

// Ошибочный опыт задания 6 допустим только в откатываемом блоке; проверяем все пять строк и откат.
await reset();
const q6 = assessment.items.find(item => item.id === 'Q6');
const dangerousDemo = q6.prompt.match(/```sql\n([\s\S]*?)```/)[1];
const demoResults = await executeStatements(dangerousDemo);
assert.equal(demoResults[1].affectedRows, 5);
assert.deepEqual(ordered(demoResults[1].rows), [101,102,103,104,105].map(check_id => ({check_id,status:'closed'})));
assert.deepEqual(await state(), initial);

await db.close();
const report = { status:'passed', domain:'Проверки деклараций сотрудников во внутреннем Compliance', datasetColumn:'employee_name', items:assessment.items.length, sqlAnswers:executed, guardedDangerousDemo:1, schema: 'passed', learningOutcomes:review.coverage, completeStateCompared:true };
await fs.writeFile(path.join(runDir, '99-package/assessment-sql-check.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report));
