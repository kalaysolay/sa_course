import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const dir = path.dirname(fileURLToPath(import.meta.url));
const fixture = fs.readFileSync(path.join(dir, 'assets/group-by-data.sql'), 'utf8');
const lecture = fs.readFileSync(path.join(dir, 'draft-v1.md'), 'utf8');
const blocks = [...lecture.matchAll(/```sql\r?\n([\s\S]*?)```/g)].map(m => m[1]);
const expected = [
  'closed|3|150\nin_review|3|50\nnew|2|0',
  'closed|declaration|2|110\nclosed|gift|1|40\nin_review|declaration|1|NULL\nin_review|gift|2|50\nnew|declaration|1|NULL\nnew|gift|1|0',
  null,
  'closed|1|40\nin_review|2|50\nnew|1|0',
  'closed|3|3|50\nin_review|3|2|25\nnew|2|1|0',
  'closed\nin_review\nnew'
];
function execute(sql) {
  return spawnSync('docker', ['exec', '-i', '-u', 'postgres', 'analystgym-pg', 'psql', '-X', '-qAt', '-U', 'postgres', '-d', 'postgres', '-v', 'ON_ERROR_STOP=1', '-P', 'null=NULL'], {
    input: `BEGIN;\n${fixture}\n${sql}\nROLLBACK;\n`, encoding: 'utf8'
  });
}
const results = [];
assert.equal(blocks.length, expected.length);
for (const [i, sql] of blocks.entries()) {
  const result = execute(sql);
  if (expected[i] === null) {
    assert.notEqual(result.status, 0);
    assert.match(result.stderr, /must appear in the GROUP BY clause/);
    results.push({ check: `lecture-block-${i + 1}`, result: 'PASS', expectedError: true });
  } else {
    assert.equal(result.status, 0, result.stderr);
    const normalized = result.stdout.trim().replace(/(\d+)\.0+(?=\||\n|$)/g, '$1');
    assert.equal(normalized, expected[i]);
    results.push({ check: `lecture-block-${i + 1}`, result: 'PASS', output: normalized });
  }
}
for (const [name, sql, value] of [
  ['empty-grouped', 'SELECT status, COUNT(*) FROM checks WHERE check_id < 0 GROUP BY status;', ''],
  ['empty-total', 'SELECT COUNT(*) FROM checks WHERE check_id < 0;', '0'],
  ['whole-total', 'SELECT COUNT(*), SUM(work_minutes) FROM checks;', '8|200'],
  ['id-fragments-groups', 'SELECT COUNT(*) FROM checks GROUP BY status, check_id ORDER BY check_id;', '1\n1\n1\n1\n1\n1\n1\n1']
]) {
  const result = execute(sql);
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout.trim(), value);
  results.push({ check: name, result: 'PASS', output: value });
}
const report = { engine: 'PostgreSQL 16.15', sourceDocumentation: 'PostgreSQL 18; проверена используемая базовая семантика', isolation: 'В каждой сессии BEGIN, только TEMP TABLE checks, ROLLBACK. При ожидаемой ошибке соединение закрывается с откатом.', results };
fs.writeFileSync(path.join(dir, 'sql-verification.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify({ status: 'PASS', checks: results.length }));
