import fs from 'node:fs/promises';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js';

// Проверяем SQL из лекции на одном исходном наборе перед каждым независимым примером.
const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const lecture = await fs.readFile(path.join(runDir, '03-lecture/draft-v2.md'), 'utf8');
const lab = await fs.readFile(path.join(runDir, '03-lecture/assets/update-lab.sql'), 'utf8');
const blocks = [...lecture.matchAll(/```sql\n([\s\S]*?)```/g)].map(match => match[1]);
assert.equal(blocks.length, 7, 'Проверяются все семь SQL-блоков лекции');
const db = new PGlite();
const state = async () => (await db.query('SELECT * FROM compliance_checks ORDER BY check_id')).rows;
const reset = async () => { await db.exec(lab); };
await reset();
const initial = await state();
assert.equal(initial.length, 5);
assert.ok(initial.every(row => typeof row.employee_name === 'string' && !Object.hasOwn(row, 'client_name')));

for (let index = 0; index < blocks.length; index++) {
  await reset();
  const results = await db.exec(blocks[index]);
  const after = await state();
  if (index === 0) {
    assert.deepEqual(after[0], { ...initial[0], assigned_to: 'Алия', status: 'in_review' });
    assert.deepEqual(after.slice(1), initial.slice(1));
    const repeat = await db.exec(blocks[index]);
    assert.equal(repeat[0].affectedRows, 0, 'Повтор не находит прежний статус new');
  }
  if (index === 1) assert.deepEqual(results[0].rows.map(row => row.check_id), [101, 102, 105]);
  if (index === 2) {
    assert.deepEqual(results[0].rows.sort((a, b) => a.check_id - b.check_id), [
      { check_id: 101, assigned_to: 'Алия', attempts: 1 },
      { check_id: 102, assigned_to: 'Алия', attempts: 2 },
      { check_id: 105, assigned_to: 'Алия', attempts: 1 }
    ]);
    assert.deepEqual(after.map(row => row.status), initial.map(row => row.status));
    assert.deepEqual(after[2], initial[2]);
    assert.deepEqual(after[3], initial[3]);
  }
  if (index === 3) {
    assert.deepEqual(results[0].rows, [{ check_id: 103, attempts: 3 }]);
    const repeat = await db.exec(blocks[index]);
    assert.deepEqual(repeat[0].rows, [{ check_id: 103, attempts: 4 }]);
  }
  if (index === 4) {
    assert.deepEqual(results[0].rows, []);
    assert.equal(results[0].affectedRows, 0);
    assert.deepEqual(after, initial);
  }
  if (index === 5) {
    assert.deepEqual(results[1].rows, [{ check_id: 101, status: 'new', assigned_to: null }]);
    assert.deepEqual(results[2].rows, [{ check_id: 101, status: 'in_review', assigned_to: 'Алия' }]);
    assert.deepEqual(results[3].rows, results[2].rows);
    assert.deepEqual(results[5].rows, results[1].rows);
    assert.deepEqual(after, initial, 'Откат восстанавливает набор');
  }
  if (index === 6) {
    assert.equal(results[1].affectedRows, 5);
    assert.equal(results[1].rows.length, 5);
    assert.ok(results[1].rows.every(row => row.status === 'closed'));
    assert.deepEqual(after, initial, 'Опыт без WHERE заканчивается откатом');
  }
}

// Отдельно подтверждаем пример из строки текста: присваивание прежнего значения тоже считает строку.
await reset();
const constant = await db.exec("UPDATE compliance_checks SET assigned_to = 'Дана' WHERE check_id = 105;");
assert.equal(constant[0].affectedRows, 1);
assert.deepEqual(await state(), initial);
const constantRepeat = await db.exec("UPDATE compliance_checks SET assigned_to = 'Дана' WHERE check_id = 105;");
assert.equal(constantRepeat[0].affectedRows, 1);
assert.deepEqual(await state(), initial);

// Сброс повторяем и после изменений: стенд воспроизводит все исходные значения в том же подключении.
await db.exec("UPDATE compliance_checks SET attempts = 10 WHERE check_id = 101;");
await reset();
assert.deepEqual(await state(), initial);
await db.close();
const report = { status: 'passed', lecture: '03-lecture/draft-v2.md', domain: 'Проверки деклараций сотрудников во внутреннем Compliance', datasetColumn: 'employee_name', sqlBlocks: blocks.length, checks: ['single-row', 'group', 'repeated-increment', 'zero-match', 'transaction-rollback', 'no-WHERE-rollback', 'same-value-count', 'reset'] };
await fs.writeFile(path.join(runDir, '99-package/writer-sql-check.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report));
