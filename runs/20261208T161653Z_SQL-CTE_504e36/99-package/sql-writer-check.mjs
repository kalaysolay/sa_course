import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js';

const run = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const db = new PGlite();
const report = { engine: '', checks: [] };
try {
  report.engine = (await db.query('SELECT version()')).rows[0].version;
  await db.exec(fs.readFileSync(path.join(run, '03-lecture/assets/cte-data.sql'), 'utf8'));
  const lecture = fs.readFileSync(path.join(run, '03-lecture/draft-v1.md'), 'utf8');
  const blocks = [...lecture.matchAll(/^```sql\n([\s\S]*?)^```/gm)].map(m => m[1]);
  const expected = [
    [{ average_gift_amount: '6400.0000000000000000' }],
    [{ gift_id: 102, employee_id: 1, amount: '8000.00' }, { gift_id: 104, employee_id: 3, amount: '15000.00' }],
    [{ employee_id: 1, employee_name: 'Айгуль' }, { employee_id: 4, employee_name: 'Данияр' }],
    [{ employee_id: 1, employee_name: 'Айгуль' }, { employee_id: 4, employee_name: 'Данияр' }],
    [1, 2, 3, 4, 5].map(employee_id => ({ employee_id })),
    [{ employee_id: 2, employee_name: 'Борис' }, { employee_id: 3, employee_name: 'Вера' }, { employee_id: 5, employee_name: 'Елена' }],
    [{ employee_id: 1, total_amount: '12000.00' }, { employee_id: 2, total_amount: '3000.00' }, { employee_id: 3, total_amount: '15000.00' }, { employee_id: 4, total_amount: '2000.00' }],
    [{ employee_id: 1, total_amount: '12000.00' }, { employee_id: 3, total_amount: '15000.00' }],
    [{ employee_id: 1, total_amount: '12000.00' }, { employee_id: 3, total_amount: '15000.00' }],
    [{ employee_id: 1, employee_name: 'Айгуль', total_amount: '12000.00' }]
  ];
  assert.equal(blocks.length, expected.length);
  for (let i = 0; i < blocks.length; i++) {
    const rows = (await db.query(blocks[i])).rows;
    const exp = expected[i];
    // Для ошибочного EXISTS проверяем пять ключей: имена уже проверены на том же наборе.
    const selected = i === 4 ? rows.map(({ employee_id }) => ({ employee_id })) : rows;
    assert.deepEqual(selected, exp, `lecture SQL block ${i + 1}`);
    report.checks.push({ id: `lecture-block-${i + 1}`, passed: true, rows });
  }
  const extra = [
    ['empty-scalar', 'SELECT (SELECT amount FROM gifts WHERE gift_id = -1) AS value', [{ value: null }]],
    ['empty-average', "SELECT AVG(amount) AS value FROM gifts WHERE declared_at >= '2027-01-01'", [{ value: null }]],
    ['not-in-null', "SELECT employee_id FROM employees WHERE employee_id NOT IN (SELECT employee_id FROM reviews WHERE status = 'open') ORDER BY employee_id", []],
    ['in-null-comparisons', 'SELECT 2 NOT IN (1, 1, 4, NULL) AS unknown, 1 NOT IN (1, 1, 4, NULL) AS matched', [{ unknown: null, matched: false }]]
  ];
  for (const [id, sql, expectedRows] of extra) {
    const rows = (await db.query(sql)).rows;
    assert.deepEqual(rows, expectedRows, id);
    report.checks.push({ id, passed: true, rows });
  }
  try {
    await db.query('SELECT (SELECT amount FROM gifts WHERE employee_id = 1) AS value');
    throw new Error('Expected PostgreSQL cardinality violation');
  } catch (error) {
    assert.equal(error.code, '21000');
    report.checks.push({ id: 'multirow-scalar', passed: true, expectedError: error.code, message: error.message });
  }
  report.passed = true;
} finally {
  await db.close();
  fs.writeFileSync(path.join(run, '99-package/sql-writer-check.json'), JSON.stringify(report, null, 2) + '\n');
}
console.log(JSON.stringify({ engine: report.engine, passed: report.passed, checks: report.checks.length }));
