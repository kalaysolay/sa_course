import fs from 'node:fs/promises';
import assert from 'node:assert/strict';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js';

// Каждый независимый пример получает новое подключение и исходный набор.
const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const lecture = await fs.readFile(path.join(runDir, '03-lecture/draft-v2.md'), 'utf8');
const lab = await fs.readFile(path.join(runDir, '03-lecture/assets/delete-lab.sql'), 'utf8');
const blocks = [...lecture.matchAll(/```sql\n([\s\S]*?)```/g)].map(match => match[1]);
assert.equal(blocks.length, 5);
const initialIds = [101, 102, 103, 104, 105, 106];
const report = [];
const ids = rows => rows.map(row => row.check_id).sort((a, b) => a - b);
const state = async db => (await db.query('SELECT * FROM compliance_checks ORDER BY check_id')).rows;
const scenario = async (name, check) => {
  const db = new PGlite();
  try {
    await db.exec(lab);
    assert.deepEqual(ids(await state(db)), initialIds);
    await check(db);
    report.push({ name, result: 'PASS' });
  } finally {
    await db.close();
  }
};

await scenario('DELETE по ID: удаляется только 101', async db => {
  const result = await db.exec(blocks[0]);
  assert.equal(result[0].affectedRows, 1);
  assert.deepEqual(ids(await state(db)), [102, 103, 104, 105, 106]);
});

await scenario('Предварительный SELECT возвращает 101/102 без изменения данных', async db => {
  const before = await state(db);
  const result = await db.exec(blocks[1]);
  assert.deepEqual(ids(result[0].rows), [101, 102]);
  assert.deepEqual(await state(db), before);
});

await scenario('Составное условие DELETE: удаляются 101/102', async db => {
  const result = await db.exec(blocks[2]);
  assert.equal(result[0].affectedRows, 2);
  assert.deepEqual(ids(await state(db)), [103, 104, 105, 106]);
});

await scenario('Слишком широкий DRAFT захватывает рабочую 103', async db => {
  const result = await db.exec("DELETE FROM compliance_checks WHERE status = 'DRAFT';");
  assert.equal(result[0].affectedRows, 3);
  assert.deepEqual(ids(await state(db)), [104, 105, 106]);
});

await scenario('Нулевой результат не ошибка: неизвестный ID 999', async db => {
  const before = await state(db);
  const result = await db.exec('DELETE FROM compliance_checks WHERE check_id = 999 RETURNING check_id;');
  assert.equal(result[0].affectedRows, 0);
  assert.deepEqual(result[0].rows, []);
  assert.deepEqual(await state(db), before);
});

await scenario('Без WHERE RESTRICT отменяет весь оператор, все шесть строк сохранены', async db => {
  const before = await state(db);
  await assert.rejects(db.exec(blocks[3]), error => error.code === '23001' && error.constraint === 'check_events_check_id_fkey');
  assert.deepEqual(await state(db), before);
  assert.deepEqual((await db.query('SELECT * FROM check_events')).rows, [{event_id: 201, check_id: 105}]);
});

await scenario('Основной прогон: RETURNING 101/102, остаток 103–106, ROLLBACK возвращает шесть', async db => {
  const before = await state(db);
  const result = await db.exec(blocks[4]);
  assert.deepEqual(ids(result[1].rows), [101, 102]);
  assert.deepEqual(ids(result[2].rows), [101, 102]);
  assert.equal(result[2].affectedRows, 2);
  assert.deepEqual(ids(result[3].rows), [103, 104, 105, 106]);
  assert.deepEqual(result[5].rows, before);
  assert.deepEqual(await state(db), before);
});

await scenario('Альтернативный COMMIT сохраняет удаление; последующий ROLLBACK его не возвращает', async db => {
  await db.exec("BEGIN; DELETE FROM compliance_checks WHERE status = 'DRAFT' AND is_test = true RETURNING check_id; COMMIT;");
  assert.deepEqual(ids(await state(db)), [103, 104, 105, 106]);
  await db.exec('ROLLBACK;');
  assert.deepEqual(ids(await state(db)), [103, 104, 105, 106]);
});

await scenario('Удаление 105 отдельно также блокируется внешним ключом', async db => {
  const before = await state(db);
  await assert.rejects(db.exec('DELETE FROM compliance_checks WHERE check_id = 105;'), error => error.code === '23001' && error.constraint === 'check_events_check_id_fkey');
  assert.deepEqual(await state(db), before);
});

const output = { engine: 'PGlite 0.6.2 (PostgreSQL)', lecture: '03-lecture/draft-v2.md', sqlBlocks: blocks.length, scenarios: report };
await fs.writeFile(path.join(runDir, '99-package/sql-verification.json'), JSON.stringify(output, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(output, null, 2));
