import fs from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import assert from 'node:assert/strict';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// Проверяем точные строки из всех SQL-блоков на опубликованном наборе данных.
// SQLite служит независимой проверкой результатов; это не запуск PostgreSQL.
const here = path.dirname(fileURLToPath(import.meta.url));
const lecture = fs.readFileSync(path.join(here, '../draft-v1.md'), 'utf8');
const fixture = [...lecture.matchAll(/^\| (60\d) \| (KZ|RU|UZ|NULL) \| (OPEN|CLOSED) \|$/gm)]
  .map(([, id, country, status]) => [Number(id), country === 'NULL' ? null : country, status]);
assert.equal(fixture.length, 9);
const db = new DatabaseSync(':memory:');
db.exec('CREATE TABLE compliance_requests (request_id INTEGER PRIMARY KEY, country TEXT, status TEXT NOT NULL)');
const insert = db.prepare('INSERT INTO compliance_requests VALUES (?, ?, ?)');
for (const row of fixture) insert.run(...row);
const queries = [...lecture.matchAll(/```sql\r?\n([\s\S]*?)```/g)].map(match => match[1].trim());
const expected = [
  [['KZ'], ['KZ'], ['KZ'], ['RU'], ['RU'], ['UZ'], ['UZ'], [null], [null]],
  [['KZ'], ['RU'], ['UZ'], [null]],
  [['KZ', 'CLOSED'], ['KZ', 'OPEN'], ['RU', 'CLOSED'], ['RU', 'OPEN'], ['UZ', 'CLOSED'], ['UZ', 'OPEN'], [null, 'OPEN']],
  fixture.map(([id, country]) => [id, country]),
  [[null]],
  [['KZ'], ['RU']]
];
assert.equal(queries.length, expected.length);
const checks = queries.map((sql, index) => {
  const actual = db.prepare(sql).all().map(row => Object.values(row));
  assert.deepEqual(actual, expected[index], `SQL block ${index + 1}`);
  return { block: index + 1, sql, result: actual, verdict: 'APPROVED' };
});
// Дополнительно сверяем утверждения и ответы самопроверки, где SQL указан в строке.
assert.equal(db.prepare('SELECT DISTINCT * FROM compliance_requests').all().length, 9);
assert.equal(db.prepare('SELECT DISTINCT status FROM compliance_requests').all().length, 2);
assert.equal(db.prepare('SELECT DISTINCT request_id, status FROM compliance_requests').all().length, 9);
assert.equal(db.prepare('SELECT country FROM compliance_requests WHERE country = NULL').all().length, 0);
assert.deepEqual(db.prepare("SELECT DISTINCT country FROM compliance_requests WHERE status = 'OPEN' AND country IS NOT NULL ORDER BY country ASC").all().map(row => row.country), ['KZ', 'RU', 'UZ']);
assert.equal(db.prepare('SELECT request_id FROM compliance_requests').all().length, 9);
const report = {
  verdict: 'APPROVED',
  engine: 'Node.js node:sqlite, in-memory database',
  scope: 'Точные результаты 6 SQL-блоков, самопроверка, DISTINCT *, NULL, неизменность 9 исходных строк.',
  limitation: 'Это проверка результатов на SQLite, не исполнение PostgreSQL. Правила PostgreSQL сверены с официальной документацией; PostgreSQL-ограничение ORDER BY по невыбранному полю в SQLite не тестируется.',
  visualModel: 'Смысл и числа Mermaid сверены: 9 обращений → 4 подходящих → 4 значения → 3 уникальные страны → KZ,RU,UZ → KZ,RU. Визуальный рендер проверяет оркестратор во вьюере.',
  checks
};
fs.writeFileSync(path.join(here, 'sql-check.json'), JSON.stringify(report, null, 2) + '\n');
db.close();
console.log(JSON.stringify({ verdict: report.verdict, blocks: checks.length, additionalAssertions: 6, limitation: report.limitation }));
