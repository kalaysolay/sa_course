import fs from 'node:fs/promises';
import assert from 'node:assert/strict';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const run = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(run, '../..');
const brief = JSON.parse(await fs.readFile(path.join(run,'01-brief/lesson-brief-final.json'),'utf8'));
const assessment = JSON.parse(await fs.readFile(path.join(run,'04-assessment/draft.json'),'utf8'));
const answers = await fs.readFile(path.join(run,'04-assessment/answers.md'),'utf8');
const lab = await fs.readFile(path.join(run,'03-lecture/assets/delete-lab.sql'),'utf8');
validateBySchemaName(root,'assessment.schema.json',assessment);
const review = deterministicAssessmentReview(brief,assessment);
assert.equal(review.verdict,'APPROVED');
assert.equal(assessment.items.length,8);
const blocks = [...answers.matchAll(/```sql\n([\s\S]*?)```/g)].map(m=>m[1]);
const sqlItems = assessment.items.filter(i=>i.sql);
assert.equal(blocks.length,sqlItems.length);
const records = [];
const ids = rows => rows.map(r=>r.check_id).sort((a,b)=>a-b);
const checks = async db => (await db.query('SELECT * FROM compliance_checks ORDER BY check_id')).rows;
const events = async db => (await db.query('SELECT * FROM check_events ORDER BY event_id')).rows;
const scenario = async (name, fn) => {
  const db = new PGlite();
  try {
    // В каждом независимом опыте временные таблицы создаются ровно один раз.
    await db.exec(lab);
    const before = await checks(db);
    assert.deepEqual(ids(before),[101,102,103,104,105,106]);
    await fn(db,before);
    records.push({name,result:'PASS'});
  } finally { await db.close(); }
};
for (let index=0;index<sqlItems.length;index++) {
  const item = sqlItems[index];
  assert.equal(blocks[index].trim(),item.sql);
  await scenario(item.id+' — SQL из answers.md',async(db,before)=>{
    const result = await db.exec(blocks[index]);
    if(item.id==='Q2') {
      assert.deepEqual(ids(result[1].rows),[101]);
      assert.deepEqual(ids(result[2].rows),[101]);
      assert.equal(result[2].affectedRows,1);
      assert.deepEqual(ids(result[3].rows),[102,103,104,105,106]);
      assert.deepEqual(ids(result[5].rows),ids(before));
    }
    if(item.id==='Q3') {
      assert.deepEqual(ids(result[1].rows),[101,102]);
      assert.deepEqual(result[1].rows.map(r=>[r.status,r.is_test]),[['DRAFT',true],['DRAFT',true]]);
      assert.deepEqual(ids(result[2].rows),[101,102]);
      assert.equal(result[2].affectedRows,2);
    }
    if(item.id==='Q4') {
      assert.deepEqual(ids(result[1].rows),[101,102]);
      assert.deepEqual(ids(result[2].rows),[101,102]);
      assert.equal(result[2].affectedRows,2);
      assert.deepEqual(ids(result[3].rows),[103,104,105,106]);
      assert.deepEqual(ids(result[5].rows),[101,102,103,104,105,106]);
    }
    if(item.id==='Q5') {
      assert.deepEqual(result[1].rows,[]);
      assert.deepEqual(result[2].rows,[]);
      assert.equal(result[2].affectedRows,0);
    }
    assert.deepEqual(await checks(db),before,'Откат сохраняет все значения, а не только ID');
    assert.deepEqual(await events(db),[{event_id:201,check_id:105}]);
  });
}
await scenario('Q3 — контрпример широкого WHERE',async(db)=>{
  const result = await db.query("DELETE FROM compliance_checks WHERE status = 'DRAFT' RETURNING check_id");
  assert.deepEqual(ids(result.rows),[101,102,103]);
  assert.deepEqual(ids(await checks(db)),[104,105,106]);
});
await scenario('Q6 — COMMIT и предел последующего ROLLBACK',async(db)=>{
  await db.exec("BEGIN; DELETE FROM compliance_checks WHERE status = 'DRAFT' AND is_test = true; COMMIT;");
  assert.deepEqual(ids(await checks(db)),[103,104,105,106]);
  await db.exec('ROLLBACK;');
  assert.deepEqual(ids(await checks(db)),[103,104,105,106]);
});
await scenario('Q7 — RESTRICT для 105 и без WHERE',async(db,before)=>{
  for(const command of ['DELETE FROM compliance_checks WHERE check_id = 105','DELETE FROM compliance_checks']) {
    await assert.rejects(db.exec(command),e=>e.code==='23001');
    assert.deepEqual(await checks(db),before);
    assert.deepEqual(await events(db),[{event_id:201,check_id:105}]);
  }
});
const report = {status:'passed',engine:'PGlite 0.6.2 (PostgreSQL)',items:8,sqlAnswerBlocks:blocks.length,checks:records,coverage:review.coverage,completeStateCompared:true};
await fs.writeFile(path.join(run,'04-assessment/review.json'),JSON.stringify(review,null,2)+'\n','utf8');
await fs.writeFile(path.join(run,'99-package/assessment-sql-check.json'),JSON.stringify(report,null,2)+'\n','utf8');
console.log(JSON.stringify(report,null,2));
