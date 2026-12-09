import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import assert from 'node:assert/strict';

const run = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(run, '..', '..');
const { validateBySchemaName } = await import(pathToFileURL(path.join(root, 'src/validation.mjs')));
const { deterministicAssessmentReview } = await import(pathToFileURL(path.join(root, 'src/pipelinePolicy.mjs')));
const { PGlite } = await import(pathToFileURL('C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js'));
const assessment = JSON.parse(fs.readFileSync(path.join(run, '04-assessment/draft.json'), 'utf8'));
const brief = JSON.parse(fs.readFileSync(path.join(run, '01-brief/lesson-brief-final.json'), 'utf8'));
const setup = fs.readFileSync(path.join(run, '03-lecture/assets/insert-lab.sql'), 'utf8').split('-- Конец подготовки.')[0];
validateBySchemaName(root, 'assessment.schema.json', assessment);
const coverage = deterministicAssessmentReview(brief, assessment);
assert.equal(coverage.verdict, 'APPROVED');
assert.equal(assessment.items.length, 9);
assert.deepEqual(Object.fromEntries(['knowledge','application','project_case'].map(type => [type,assessment.items.filter(item=>item.type===type).length])), {knowledge:3,application:5,project_case:1});
const checks = ['schema_and_coverage_PASS', 'item_counts_3_5_1'];
const db = new PGlite();
try {
  await db.exec(setup);
  const clean = async () => db.exec('TRUNCATE insert_review_tasks, insert_requests RESTART IDENTITY;');
  for (const item of assessment.items.filter(item=>item.solutionSql)) {
    await clean();
    const r = await db.exec(item.solutionSql);
    if (item.id.endsWith('A4')) {
      assert.equal(r[1].rows.length, 1);
      assert.equal(r[1].rows[0].status, 'new');
      assert.equal(r[1].rows[0].comment, null);
      assert.equal(r[2].rows[0].employee_id, 102);
      assert.equal(r[4].rows[0].after_rollback, 0);
    } else if (item.id.endsWith('A5')) {
      assert.deepEqual(r[2].rows.map(v=>[v.request_code,v.status,v.comment]), [['EX69-005A','new',null],['EX69-005B','in_review','Передана офицеру']]);
      assert.equal(r[4].rows[0].after_rollback, 0);
    } else if (item.id.endsWith('A6')) {
      assert.deepEqual(r[2].rows.map(v=>v.request_code), ['EX69-006A','EX69-006B']);
      assert.equal(r[3].rows.length,2);
      assert.deepEqual(r[4].rows.map(v=>[v.request_code,v.task_status]), [['EX69-006A','queued'],['EX69-006B','queued']]);
      assert.equal(r[5].rows.length,0);
      assert.equal(r[6].rows[0].request_count,3);
      assert.equal(r[7].rows[0].task_count,2);
      assert.equal(r[9].rows[0].requests_after,0);
      assert.equal(r[10].rows[0].tasks_after,0);
    } else if (item.id.endsWith('A8')) {
      assert.deepEqual(r[2].rows.map(v=>[v.request_code,v.employee_id,v.status]), [['EX69-008A',101,'new'],['EX69-008B',102,'new']]);
      assert.equal(r[4].rows[0].after_rollback,0);
    } else if (item.id.endsWith('P9')) {
      assert.equal(r[1].rows.length,3);
      assert.deepEqual(r[3].rows.map(v=>v.request_code), ['P69-A','P69-B']);
      assert.deepEqual(r[5].rows.map(v=>[v.request_code,v.task_status]), [['P69-A','queued'],['P69-B','queued']]);
      assert.equal(r[6].rows[0].request_count,3);
      assert.equal(r[7].rows[0].task_count,2);
      assert.equal(r[9].rows[0].requests_after,0);
      assert.equal(r[10].rows[0].tasks_after,0);
    }
    checks.push(item.id+'_solution_PASS');
  }
  for (const item of assessment.items.filter(item=>item.errorCases)) {
    for (const c of item.errorCases) {
      await clean();
      if (c.prepareSql) await db.exec(c.prepareSql);
      await db.exec('BEGIN;');
      let failed = false;
      try { await db.exec(c.sql); } catch (e) { assert.equal(e.code,c.sqlstate); failed=true; }
      assert.equal(failed,true);
      await db.exec('ROLLBACK;');
      const count = await db.query('SELECT COUNT(*)::int AS n FROM insert_requests');
      assert.equal(count.rows[0].n,c.prepareSql ? 1 : 0);
      checks.push(item.id+'_'+c.name+'_'+c.sqlstate+'_PASS');
    }
  }
  // Самостоятельная неуспешная команда: проверяем отсутствие частичных строк
  // до любой явной отмены транзакции средствами ученика.
  await clean();
  const atomic = assessment.items.find(item=>item.id.endsWith('A8')).errorCases[0];
  try { await db.exec(atomic.sql); } catch (e) { assert.equal(e.code,'23503'); }
  assert.equal((await db.query('SELECT COUNT(*)::int AS n FROM insert_requests')).rows[0].n,0);
  checks.push('multirow_statement_no_partial_rows_PASS');
  // Проверяем повторы сквозного кейса без нового ROLLBACK/пустой таблицы.
  const project = assessment.items.find(item=>item.id.endsWith('P9')).solutionSql;
  await db.exec(project.split('ROLLBACK;')[0]+'COMMIT;');
  const repeatTasks = "INSERT INTO insert_review_tasks (request_id) SELECT request_id FROM insert_requests WHERE status='new';";
  try { await db.exec(repeatTasks); assert.fail('expected unique'); } catch(e) { assert.equal(e.code,'23505'); }
  const repeatRequests = "INSERT INTO insert_requests (request_code,employee_id,counterparty) VALUES ('P69-A',101,'Омега');";
  try { await db.exec(repeatRequests); assert.fail('expected unique'); } catch(e) { assert.equal(e.code,'23505'); }
  assert.equal((await db.query('SELECT COUNT(*)::int AS n FROM insert_review_tasks')).rows[0].n,2);
  assert.equal((await db.query('SELECT COUNT(*)::int AS n FROM insert_requests')).rows[0].n,3);
  checks.push('project_repeat_requests_and_tasks_UNIQUE_PASS');
  console.log(JSON.stringify({status:'PASS',engine:'PGlite 0.6.2',checks,coverage:coverage.coverage,limits:'Встроенный PostgreSQL-движок; отдельный сервер PostgreSQL и конкретный SQL-клиент не проверялись.'},null,2));
} finally {
  await db.close();
}
