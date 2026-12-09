import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const run = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(run,'../..');
const draft = JSON.parse(await fs.readFile(path.join(run,'04-assessment/draft.json'),'utf8'));
const brief = JSON.parse(await fs.readFile(path.join(run,'01-brief/lesson-brief-final.json'),'utf8'));
validateBySchemaName(root,'assessment.schema.json',draft);
const review = deterministicAssessmentReview(brief,draft);
assert.equal(review.verdict,'APPROVED');
assert.equal(draft.items.length,9);
assert(draft.items.some(i=>i.type==='project_case'));
assert(draft.items.every(i=>i.question && i.expectedResult && i.explanation && i.criteria.length && i.learningOutcomes.length));
assert.equal(new Set(draft.items.map(i=>i.id)).size,9);
assert(!JSON.stringify(draft).includes('client_code'));
assert(!JSON.stringify(draft).includes('код клиента'));
const blocks = str => [...str.matchAll(/```sql\n([\s\S]*?)```/g)].map(m=>m[1]);
const byId = id => draft.items.find(i=>i.id===id);
const db = new PGlite();
const checks = [];
const pass = name => checks.push({name,result:'PASS'});
let runtime;
try {
  runtime = (await db.query('SELECT version()')).rows[0].version;
  await db.exec(blocks(byId('L72-02').question)[0]);
  assert.equal((await db.query("SELECT column_name FROM information_schema.columns WHERE table_schema='public' AND table_name='compliance_notes_l72' ORDER BY ordinal_position")).rows.length,2);
  pass('L72-02: определение создаёт две колонки');
  await db.exec(blocks(byId('L72-05').expectedResult)[0]);
  assert.deepEqual((await db.query("SELECT column_name FROM information_schema.columns WHERE table_schema='public' AND table_name='compliance_drafts_l72' ORDER BY ordinal_position")).rows.map(r=>r.column_name),['check_id','employee_code','analyst_note']);
  pass('L72-05: исправленный SQL выполняется и создаёт три колонки, включая employee_code');
  const caseResults = await db.exec(blocks(byId('L72-06').expectedResult).join('\n'));
  assert.equal(caseResults.at(-1).rows.length,0);
  pass('L72-06: самостоятельное CREATE и SELECT дают 0 строк');
  const insertResults = await db.exec(blocks(byId('L72-07').expectedResult).join('\n'));
  const row = insertResults.at(-1).rows[0];
  assert.equal(insertResults.at(-1).rows.length,1);
  assert.equal(row.employee_code,'000045');
  assert.equal(String(row.gift_amount),'25000.50');
  assert.equal(row.requires_follow_up,true);
  pass('L72-07: одна запись, ведущие нули, точная сумма и boolean сохранены');
  const meta = (await db.query(blocks(byId('L72-08').expectedResult)[0])).rows;
  assert.deepEqual(meta.map(r=>r.column_name),['gift_id','employee_code','reviewed_on','requires_follow_up','gift_amount','review_note']);
  assert.equal(meta[1].data_type,'character varying');
  assert.equal(meta[1].character_maximum_length,12);
  assert.equal(meta[4].numeric_precision,10);
  assert.equal(meta[4].numeric_scale,2);
  pass('L72-08: порядок, длина varchar и precision/scale совпадают с требованиями');
  await db.exec(blocks(byId('L72-09').question)[0]);
  const after = (await db.query(blocks(byId('L72-08').expectedResult)[0])).rows;
  assert.deepEqual(after,meta);
  pass('L72-09: IF NOT EXISTS не изменяет существующие шесть колонок');
  await assert.rejects(db.exec(blocks(byId('L72-09').question)[0].replace(' IF NOT EXISTS','')),error=>error.code==='42P07');
  pass('L72-09: повторное обычное CREATE отклонено с duplicate_table');
  await db.exec('CREATE TABLE public.assessment_numeric_l72 (score numeric(5,2));');
  for(const [value,expected] of [['125.50','125.50'],['12.345','12.35'],['-12.50','-12.50']]) {
    const result = await db.query(`INSERT INTO public.assessment_numeric_l72(score) VALUES (${value}) RETURNING score`);
    assert.equal(String(result.rows[0].score),expected);
  }
  await assert.rejects(db.query('INSERT INTO public.assessment_numeric_l72(score) VALUES (1250.50)'),error=>error.code==='22003');
  pass('L72-04: точность, округление, отрицательное число и переполнение подтверждены');
} finally {
  await db.close();
}
const report = {
  ...review, schema:'PASS', itemCount:draft.items.length,
  semanticSelfCheck:{criteriaAndExplanations:'PASS',projectCase:'PASS',theme:'Внутренний Compliance: декларации сотрудников и рассмотрение подарков',scope:'CREATE TABLE и базовые типы; синтаксис ограничений не требуется',issues:[]},
  sqlVerification:{runtime,environment:'PGlite 0.6.2, изолированная база в памяти; это не отдельный сервер PostgreSQL 18',checks}
};
await fs.writeFile(path.join(run,'04-assessment/self-check.json'),JSON.stringify(report,null,2)+'\n','utf8');
console.log(JSON.stringify(report,null,2));
