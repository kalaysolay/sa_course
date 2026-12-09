import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js';

const run = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = file => fs.readFileSync(path.join(run,file),'utf8');
const assessment = JSON.parse(read('04-assessment/draft.json'));
const brief = JSON.parse(read('01-brief/lesson-brief-final.json'));
const required = ['topicId','items'];
for (const key of required) assert.ok(assessment[key],`missing ${key}`);
assert.equal(assessment.topicId,'SQL-CTE');
assert.equal(assessment.items.length,9);
assert.equal(new Set(assessment.items.map(i=>i.id)).size,9);
const known = new Set(brief.learningOutcomes.map(o=>o.id));
for (const item of assessment.items) {
  for (const key of ['id','type','question','answer','explanation','criteria','learningOutcomes']) assert.ok(item[key]?.length,`${item.id}: ${key}`);
  for (const lo of item.learningOutcomes) assert.ok(known.has(lo),`unknown ${lo}`);
}
const coverage = Object.fromEntries([...known].map(lo=>[lo,assessment.items.filter(i=>i.learningOutcomes.includes(lo)).map(i=>i.id)]));
assert.ok(Object.values(coverage).every(ids=>ids.length));
assert.ok(assessment.items.some(i=>i.type==='project_case'));
fs.writeFileSync(path.join(run,'04-assessment/self-check.json'),JSON.stringify({verdict:'APPROVED',schemaRequiredFields:'APPROVED',itemCount:9,uniqueIds:true,allItemsHaveAnswersExplanationsCriteria:true,projectCase:'CTE-07',coverage,issues:[]},null,2)+'\n','utf8');

const db = new PGlite();
const engine = (await db.query('SELECT version() AS version')).rows[0].version;
await db.exec(read('03-lecture/assets/cte-data.sql'));
const checks = [];
const normalize = rows => rows.map(row=>Object.fromEntries(Object.entries(row).map(([key,value])=>[key,typeof value==='string' && /^-?\d+(\.\d+)?$/.test(value)?Number(value):value])));
async function check(id,sql,expected) {
  const rows = normalize((await db.query(sql)).rows);
  assert.deepEqual(rows,expected,id);
  checks.push({id,passed:true,rows});
}
async function errorCheck(id,sql,code) {
  let caught;
  try { await db.query(sql); } catch (error) { caught=error; }
  assert.equal(caught?.code,code,id);
  checks.push({id,passed:true,expectedError:code,message:caught.message});
}
for (const item of assessment.items.filter(i=>i.solutionSql)) await check(item.id,item.solutionSql,item.expectedRows);
const get = id => assessment.items.find(i=>i.id===id);
const extract = item => item.question.match(/```sql\n([\s\S]*?)\n```/)[1];
await check('CTE-02-missing-inner-period',get('CTE-02').solutionSql.replace("WHERE declared_at >= '2026-11-01' AND declared_at < '2026-12-01'",''),[{gift_id:104,employee_id:3,amount:15000}]);
await check('CTE-03-original-from',extract(get('CTE-03')),get('CTE-03').expectedRows);
await check('CTE-04-uncorrelated',extract(get('CTE-04')),[{employee_id:1,employee_name:'Айгуль'},{employee_id:2,employee_name:'Борис'},{employee_id:3,employee_name:'Вера'},{employee_id:4,employee_name:'Данияр'},{employee_id:5,employee_name:'Елена'}]);
await check('CTE-05-not-in-null',extract(get('CTE-05')),[]);
await errorCheck('CTE-06-multirow-scalar',extract(get('CTE-06')),'21000');
await db.exec('BEGIN; INSERT INTO reviews(review_id,employee_id,status) VALUES(206,1,\'open\');');
await check('CTE-08-third-review',get('CTE-07').solutionSql,get('CTE-07').expectedRows);
await db.exec('ROLLBACK;');
await check('CTE-08-empty-period',get('CTE-07').solutionSql.replaceAll('2026-11-01','2026-09-01').replaceAll('2026-12-01','2026-10-01'),[]);
await check('CTE-08-empty-average',"SELECT AVG(amount) AS value FROM gifts WHERE declared_at >= '2026-09-01' AND declared_at < '2026-10-01'",[{value:null}]);
await check('CTE-08-period-boundaries',"SELECT gift_id FROM gifts WHERE declared_at >= '2026-11-01' AND declared_at < '2026-12-01' ORDER BY gift_id",[101,102,103,104,105].map(gift_id=>({gift_id})));
await check('CTE-08-equal-threshold',"WITH totals(employee_id,total_amount) AS (VALUES(1,8000),(2,8000)) SELECT employee_id FROM totals WHERE total_amount > (SELECT AVG(total_amount) FROM totals)",[]);
await errorCheck('CTE-03-scope-after-statement','SELECT * FROM employee_totals','42P01');
await check('CTE-09-average-including-zero',"SELECT SUM(g.amount) / (SELECT COUNT(*) FROM employees) AS value FROM gifts AS g WHERE g.declared_at >= '2026-11-01' AND g.declared_at < '2026-12-01'",[{value:6400}]);
const report = {engine,lessonDialect:'PostgreSQL 18',runtimeNote:'Проверен совместимый SELECT-синтаксис в PostgreSQL 19.0/PGlite; источники и диалект лекции — PostgreSQL 18.',passed:true,checkCount:checks.length,checks};
fs.writeFileSync(path.join(run,'99-package/sql-assessment-check.json'),JSON.stringify(report,null,2)+'\n','utf8');
await db.close();
console.log(JSON.stringify({passed:true,checkCount:checks.length,coverage},null,2));
