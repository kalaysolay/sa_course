// Проверяем результаты базовых сравнений и NULL; особенности синтаксиса
// PostgreSQL сверены отдельно по официальным источникам.
import fs from 'node:fs';
import assert from 'node:assert/strict';
import { DatabaseSync } from 'node:sqlite';
const db = new DatabaseSync(':memory:');
db.exec('CREATE TABLE compliance_requests(request_id INTEGER, status TEXT, risk_score INTEGER)');
const insert = db.prepare('INSERT INTO compliance_requests VALUES (?, ?, ?)');
for (const row of [[101,'new',69],[102,'review',70],[103,'new',71],[104,'done',0],[105,'new',null],[106,'review',85]]) insert.run(...row);
const cases = [
  ["status = 'new'",[101,103,105]], ['risk_score >= 70',[102,103,106]],
  ['risk_score > 70',[103,106]], ['risk_score < 70',[101,104]],
  ['risk_score <= 70',[101,102,104]], ['risk_score = 70',[102]],
  ["status <> 'new'",[102,104,106]], ['risk_score <> 70',[101,103,104,106]],
  ['risk_score IS NULL',[105]], ['risk_score IS NOT NULL',[101,102,103,104,106]],
  ['risk_score = NULL',[]], ["status = 'archived'",[]],
];
const results = cases.map(([condition,expected]) => {
  const actual = db.prepare('SELECT request_id FROM compliance_requests WHERE '+condition).all().map(row=>row.request_id).sort((a,b)=>a-b);
  assert.deepEqual(actual,expected,condition);
  return {condition,expected,actual,status:'PASS'};
});
fs.writeFileSync(new URL('./row-results.json',import.meta.url),JSON.stringify({engine:'SQLite',scope:'Basic comparisons and NULL results only; PostgreSQL syntax verified against official documentation.',cases:results},null,2)+'\n','utf8');
console.log('PASS: '+results.length+' row-result checks');
