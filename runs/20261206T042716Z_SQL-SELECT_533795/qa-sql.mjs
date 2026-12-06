import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { deterministicAssessmentReview } from '../../src/pipelinePolicy.mjs';
import { validateBySchemaName } from '../../src/validation.mjs';

// Проверяем ровно SQL-примеры урока и эталоны на том же учебном наборе.
const runDir = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(runDir, '../..');
const readJson = name => JSON.parse(fs.readFileSync(path.join(runDir, name), 'utf8'));
const brief = readJson('01-brief/lesson-brief-final.json');
const assessment = readJson('04-assessment/draft.json');
validateBySchemaName(root, 'assessment.schema.json', assessment);
const review = deterministicAssessmentReview(brief, assessment);
assert.equal(review.verdict, 'APPROVED');
assert.equal(assessment.items.length, 9);
assert.equal(assessment.items.filter(item => item.type === 'short_answer').length, 5);
assert.equal(assessment.items.filter(item => item.type === 'exercise').length, 3);
assert.equal(assessment.items.filter(item => item.type === 'project_case').length, 1);
for (const item of assessment.items) {
  assert.ok(item.answer && item.explanation && item.acceptanceCriteria.length, item.id);
  assert.ok(item.learningOutcomes.length, item.id);
}
const db = new DatabaseSync(':memory:');
db.exec('CREATE TABLE compliance_checks (check_id INTEGER, client_id TEXT, status TEXT, required_documents INTEGER, received_documents INTEGER);');
const insert = db.prepare('INSERT INTO compliance_checks VALUES (?, ?, ?, ?, ?)');
for (const row of assessment.dataset.rows) insert.run(...row);
const normalize = sql => sql.replace(/\s+/g, ' ').trim();
const expected = new Map();
const add = (sql, columns, rows) => expected.set(normalize(sql), { columns, rows });
const rows = assessment.dataset.rows;
add('SELECT check_id FROM compliance_checks;', ['check_id'], rows.map(r => [r[0]]));
add('SELECT check_id, client_id, status FROM compliance_checks;', ['check_id','client_id','status'], rows.map(r => r.slice(0,3)));
add('SELECT client_id, check_id, status FROM compliance_checks;', ['client_id','check_id','status'], rows.map(r => [r[1],r[0],r[2]]));
add('SELECT status FROM compliance_checks;', ['status'], rows.map(r => [r[2]]));
add('SELECT * FROM compliance_checks;', assessment.dataset.columns, rows);
add('SELECT check_id AS check_number, status FROM compliance_checks;', ['check_number','status'], rows.map(r => [r[0],r[2]]));
add('SELECT check_id, required_documents - received_documents AS missing_documents FROM compliance_checks;', ['check_id','missing_documents'], rows.map(r => [r[0],r[3]-r[4]]));
add('SELECT check_id client_id FROM compliance_checks;', ['client_id'], rows.map(r => [r[0]]));
add('SELECT check_id, client_id FROM compliance_checks;', ['check_id','client_id'], rows.map(r => [r[0],r[1]]));
add("SELECT 'status' AS selected_value FROM compliance_checks;", ['selected_value'], rows.map(() => ['status']));
add('SELECT check_id, status FROM compliance_checks;', ['check_id','status'], rows.map(r => [r[0],r[2]]));
add('SELECT check_id AS check_number FROM compliance_checks;', ['check_number'], rows.map(r => [r[0]]));
add('SELECT client_id, check_id FROM compliance_checks;', ['client_id','check_id'], rows.map(r => [r[1],r[0]]));
add('SELECT status, check_id AS check_number FROM compliance_checks;', ['status','check_number'], rows.map(r => [r[2],r[0]]));
add('SELECT check_id AS check_number, client_id, required_documents - received_documents AS missing_documents FROM compliance_checks;', ['check_number','client_id','missing_documents'], rows.map(r => [r[0],r[1],r[3]-r[4]]));
const bag = values => values.map(row => JSON.stringify(row)).sort();
const checks = [];
const execute = (sql, source) => {
  sql = normalize(sql);
  if (sql === 'SELECT check_number FROM compliance_checks;') {
    assert.throws(() => db.prepare(sql), /no such column/);
    checks.push({ source, sql, result: 'EXPECTED_ERROR', reason: 'Нет исходного поля check_number' });
    return;
  }
  const target = expected.get(sql);
  assert.ok(target, `Нет эталона для блока: ${source}: ${sql}`);
  const statement = db.prepare(sql);
  const columns = statement.columns().map(column => column.name);
  const actual = statement.all().map(row => columns.map(column => row[column]));
  assert.deepEqual(columns, target.columns, source);
  assert.deepEqual(bag(actual), bag(target.rows), source);
  checks.push({ source, sql, result: 'PASS', columns, rowCount: actual.length });
};
for (const name of ['03-lecture/final.md','04-assessment/exercises.md','04-assessment/answers.md']) {
  const markdown = fs.readFileSync(path.join(runDir, name), 'utf8');
  let number = 0;
  for (const match of markdown.matchAll(/```sql\r?\n([\s\S]*?)```/g)) execute(match[1], `${name}:block-${++number}`);
}
for (const item of assessment.items) {
  if (!item.answer || typeof item.answer !== 'object') continue;
  for (const key of ['sql','fixedSql','aliasSql']) {
    if (!item.answer[key]) continue;
    execute(item.answer[key], `draft.json:${item.id}.${key}`);
  }
  if (item.answer.columns && item.answer.rows) {
    const target = expected.get(normalize(item.answer.sql));
    assert.deepEqual(item.answer.columns, target.columns, item.id);
    assert.deepEqual(bag(item.answer.rows), bag(target.rows), item.id);
  }
}
const unchanged = db.prepare('SELECT * FROM compliance_checks;').all().map(row => assessment.dataset.columns.map(column => row[column]));
assert.deepEqual(bag(unchanged), bag(rows));
db.close();
const report = {
  status: 'PASS',
  engine: 'Node.js node:sqlite, in-memory fixture',
  limitation: 'Выполнен переносимый базовый синтаксис. SQLite не заменяет интеграционную проверку PostgreSQL; особенности PostgreSQL сверены в семантическом ревью лекции.',
  datasetRows: rows.length,
  assessmentItems: assessment.items.length,
  coverage: review.coverage,
  sqlBlocksChecked: checks.length,
  successfulExecutions: checks.filter(check => check.result === 'PASS').length,
  expectedErrors: checks.filter(check => check.result === 'EXPECTED_ERROR').length,
  sourceDataUnchanged: true,
  checks
};
fs.writeFileSync(path.join(runDir, '04-assessment/review.json'), JSON.stringify(review, null, 2) + '\n');
fs.writeFileSync(path.join(runDir, 'qa-sql.json'), JSON.stringify(report, null, 2) + '\n');
console.log(JSON.stringify({status:report.status,items:report.assessmentItems,sqlBlocksChecked:report.sqlBlocksChecked,successfulExecutions:report.successfulExecutions,expectedErrors:report.expectedErrors,coverage:report.coverage}));
