import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';

const runDir = path.resolve(import.meta.dirname, '..');
const finalPath = path.join(runDir, '03-lecture/final.md');
const lecturePath = fs.existsSync(finalPath) ? finalPath : path.join(runDir, '03-lecture/draft-v1.md');
const lecture = fs.readFileSync(lecturePath, 'utf8');
const blocks = [...lecture.matchAll(/```sql\r?\n([\s\S]*?)```/g)].map(m => m[1].trim());
const dataRows = [...lecture.matchAll(/^\| (10\d) \| (open|closed) \| (\d+|NULL) \| (\d{4}-\d{2}-\d{2}) \|$/gm)]
  .map(m => m.slice(1));
assert.equal(blocks.length, 7, 'Проверяем все семь полных запросов лекции');
assert.equal(dataRows.length, 15, 'Восемь исходных строк и семь строк итогового результата');
const fixture = dataRows.slice(0, 8);
const displayedFinal = dataRows.slice(8);

function sql(query) {
  const result = spawnSync('docker', ['exec', '-i', 'course-lesson60-sql-check', 'psql', '-X', '-U', 'postgres', '-d', 'postgres', '-v', 'ON_ERROR_STOP=1', '-At', '-F', '|', '-P', 'null=NULL'], { input: query, encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.error?.message);
  return result.stdout.trim().split(/\r?\n/).filter(Boolean).map(line => line.split('|'));
}

sql(`CREATE TABLE compliance_checks (id integer PRIMARY KEY, status text NOT NULL, risk_score integer, created_at date NOT NULL);\nINSERT INTO compliance_checks VALUES ${fixture.map(([id, status, risk, date]) => `(${id},'${status}',${risk},'${date}')`).join(',')};`);
const results = blocks.map(sql);
assert.deepEqual(results[0].map(r => r[0]).sort(), ['101', '102', '104', '105', '106', '107', '108']);
assert.deepEqual(results[1].map(r => r[1]), ['2026-10-30', '2026-11-01', '2026-11-01', '2026-11-01', '2026-11-02', '2026-11-02', '2026-11-04']);
assert.deepEqual(results[2].map(r => r[1]), ['2026-11-04', '2026-11-02', '2026-11-02', '2026-11-01', '2026-11-01', '2026-11-01', '2026-10-30']);
assert.deepEqual(results[3].map(r => r[0]), ['105', '106', '104', '102', '108', '101', '107']);
assert.deepEqual(results[4].map(r => r[1]), ['NULL', 'NULL', '80', '80', '80', '40', '20']);
assert.deepEqual(results[5].map(r => r[1]), ['80', '80', '80', '40', '20', 'NULL', 'NULL']);
assert.deepEqual(results[6], displayedFinal, 'Итоговая таблица в лекции должна совпадать с PostgreSQL');
const version = sql('SHOW server_version;')[0][0];
const report = {
  status: 'PASSED',
  engine: `PostgreSQL ${version}`,
  container: 'course-lesson60-sql-check (isolated, temporary, no project data)',
  lecture: path.relative(runDir, lecturePath),
  queries: blocks.length,
  fixtureRows: fixture.length,
  finalOrder: results[6].map(r => Number(r[0])),
  note: 'Документация источников закреплена на PostgreSQL 18; фактическая проверка базового синтаксиса выполнена на доступном PostgreSQL 16. Неоднозначные равенства проверены по группам, без выдуманной гарантии порядка.'
};
fs.writeFileSync(path.join(runDir, '98-checks/sql-verification.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
