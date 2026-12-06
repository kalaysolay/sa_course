import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(runDir, '../..');
const load = relative => JSON.parse(fs.readFileSync(path.join(runDir, relative), 'utf8'));
const assessment = load('04-assessment/draft.json');
const brief = load('01-brief/lesson-brief-final.json');
validateBySchemaName(root, 'assessment.schema.json', assessment);
assert.equal(assessment.topicId, brief.topicId);
assert.equal(assessment.items.length, 9);
assert.equal(new Set(assessment.items.map(item => item.id)).size, 9);

const lecture = fs.readFileSync(path.join(runDir, '03-lecture/final.md'), 'utf8');
const lectureRows = lecture.split(/\r?\n/).filter(line => /^\| 10\d \|/.test(line)).map(line => {
  const values = line.split('|').slice(1, -1).map(value => value.trim());
  return values.map((value, index) => value === 'NULL' ? null : index === 1 ? value : Number(value));
});
assert.deepEqual(assessment.dataset.rows, lectureRows, 'Учебные строки должны совпадать с лекцией');

const review = deterministicAssessmentReview(brief, assessment);
assert.equal(review.verdict, 'APPROVED');
assert.deepEqual(assessment.coverage, review.coverage);
for (const item of assessment.items) {
  assert.ok(item.prompt && item.answer?.explanation && item.acceptanceCriteria?.length, item.id);
  for (const lo of item.learningOutcomes) assert.ok(brief.learningOutcomes.some(outcome => outcome.id === lo));
}
assert.ok(assessment.items.some(item => item.type === 'project_case'));

const db = new DatabaseSync(':memory:');
db.exec('CREATE TABLE compliance_checks (check_id INTEGER PRIMARY KEY, status TEXT, risk_score INTEGER, assignee_id INTEGER)');
const insert = db.prepare('INSERT INTO compliance_checks VALUES (?, ?, ?, ?)');
for (const row of assessment.dataset.rows) insert.run(...row);
const checkedQueries = [];
for (const item of assessment.items) {
  const queries = [
    ...(item.answer.sql ? [{ label: 'Ключ ответа', sql: item.answer.sql, expectedIds: item.answer.expectedIds }] : []),
    ...(item.validationQueries || [])
  ];
  for (const query of queries) {
    const actualIds = db.prepare(query.sql).all().map(row => row.check_id).sort((a, b) => a - b);
    assert.deepEqual(actualIds, [...query.expectedIds].sort((a, b) => a - b), `${item.id}: ${query.label}`);
    checkedQueries.push({ itemId: item.id, ...query, actualIds, status: 'PASSED' });
  }
}
db.close();

for (const relative of ['04-assessment/exercises.md', '04-assessment/answers.md']) {
  const text = fs.readFileSync(path.join(runDir, relative), 'utf8');
  assert.equal((text.match(/^## [1-9]\. /gm) || []).length, 9, relative);
  assert.equal((text.match(/^```/gm) || []).length % 2, 0, relative);
}
const report = {
  status: 'PASSED',
  engine: 'node:sqlite, DatabaseSync, in-memory',
  limitations: 'Проверены переносимые SELECT-ключи и контрпримеры на учебных данных. Это не интеграционная проверка PostgreSQL и не проверка PostgreSQL-ошибки исходной записи OR с одиночной строкой.',
  itemCount: assessment.items.length,
  datasetRowsMatchLecture: true,
  allItemsHaveExplanationsAndObservableCriteria: true,
  assessmentReview: review,
  checkedQueryCount: checkedQueries.length,
  checkedQueries
};
fs.writeFileSync(path.join(runDir, '04-assessment/sql-validation.json'), `${JSON.stringify(report, null, 2)}\n`, 'utf8');
console.log(JSON.stringify({ status: report.status, itemCount: report.itemCount, checkedQueryCount: report.checkedQueryCount, coverage: review.coverage }, null, 2));
