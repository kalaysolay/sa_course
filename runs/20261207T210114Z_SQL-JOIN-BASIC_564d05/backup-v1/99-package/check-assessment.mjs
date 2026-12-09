import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(runDir, '../..');
const read = name => JSON.parse(fs.readFileSync(path.join(runDir, name), 'utf8'));
const brief = read('01-brief/lesson-brief-final.json');
const assessment = read('04-assessment/draft.json');
validateBySchemaName(root, 'assessment.schema.json', assessment);
assert.deepEqual(assessment.dataset.requests, brief.projectUsage.dataset.requests);
assert.deepEqual(assessment.dataset.checks, brief.projectUsage.dataset.checks);
assert.equal(assessment.items.length, 8);
assert.ok(assessment.items.some(item => item.type === 'project_case'));
for (const item of assessment.items) {
  assert.ok(item.answer && item.explanation && item.acceptanceCriteria.length && item.learningOutcomes.length);
}
const review = deterministicAssessmentReview(brief, assessment);
assert.equal(review.verdict, 'APPROVED');
assert.deepEqual(review.coverage, assessment.coverage);
for (const relative of ['04-assessment/exercises.md', '04-assessment/answers.md', '05-project/task.md']) {
  const markdown = fs.readFileSync(path.join(runDir, relative), 'utf8');
  assert.equal((markdown.match(/^```/gm) || []).length % 2, 0, relative);
  assert.ok(!markdown.includes('\uFFFD'), relative);
}
const db = new DatabaseSync(':memory:');
db.exec('CREATE TABLE requests (request_id INTEGER PRIMARY KEY, client_name TEXT NOT NULL); CREATE TABLE checks (check_id INTEGER PRIMARY KEY, request_id INTEGER NOT NULL, result TEXT);');
for (const row of assessment.dataset.requests) db.prepare('INSERT INTO requests VALUES (?, ?)').run(row.request_id, row.client_name);
for (const row of assessment.dataset.checks) db.prepare('INSERT INTO checks VALUES (?, ?, ?)').run(row.check_id, row.request_id, row.result);
const byId = Object.fromEntries(assessment.items.map(item => [item.id, item]));
const expected = {
  '04-assessment/exercises.md': [byId.A4.expectedRows, byId.A5.expectedRowsOn, byId.A5.expectedRowsWhere, [], []],
  '04-assessment/answers.md': [byId.A2.expectedRows, byId.A3.expectedRows, byId.A6.expectedRows, byId.A7.expectedRows]
};
let executed = 0;
for (const [relative, rowsPerBlock] of Object.entries(expected)) {
  const markdown = fs.readFileSync(path.join(runDir, relative), 'utf8');
  const blocks = [...markdown.matchAll(/^```sql\s*\r?\n([\s\S]*?)^```/gm)];
  assert.equal(blocks.length, rowsPerBlock.length, relative);
  for (const [index, block] of blocks.entries()) {
    const actual = db.prepare(block[1]).all().map(row => Object.values(row));
    assert.deepEqual(actual, rowsPerBlock[index], `${relative} block ${index + 1}`);
    executed++;
  }
}
db.close();
const report = {
  schema: 'passed', dataset: 'exact brief match', items: assessment.items.length,
  markdown: 'balanced fences; valid UTF-8 text',
  sql: { engine: 'node:sqlite; portable SELECT result verification, not PostgreSQL dialect execution', queries: executed, expectedRows: 'all match' },
  review
};
fs.writeFileSync(path.join(runDir, '99-package/assessment-check-report.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
