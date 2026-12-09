import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';

const runDir = path.resolve(import.meta.dirname, '..');
const assessment = JSON.parse(fs.readFileSync(path.join(runDir, '04-assessment/draft.json'), 'utf8'));
const verified = [];
for (const item of assessment.items.filter(item => item.expectedIds)) {
  const query = item.answerSql || item.givenSql;
  assert.ok(query, `${item.id}: SQL для ожидаемой последовательности должен существовать`);
  const result = spawnSync('docker', ['exec', '-i', 'course-lesson60-sql-check', 'psql', '-X', '-U', 'postgres', '-d', 'postgres', '-v', 'ON_ERROR_STOP=1', '-At', '-F', '|', '-P', 'null=NULL'], { input: query, encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.error?.message);
  const ids = result.stdout.trim().split(/\r?\n/).filter(Boolean).map(row => Number(row.split('|')[0]));
  assert.deepEqual(ids, item.expectedIds, `${item.id}: ожидаемый порядок должен совпадать с SQL`);
  verified.push({ item: item.id, ids });
}
assert.equal(verified.length, 5, 'Проверены все пять однозначных SQL-ответов');
const report = { status: 'PASSED', engine: 'PostgreSQL 16.15', verified };
fs.writeFileSync(path.join(runDir, '98-checks/assessment-sql-verification.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
