import fs from 'node:fs';
import assert from 'node:assert/strict';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/sql-cte-pglite-0.6.2/package/dist/index.js';

// Проверяем учебный SQL в новой базе в памяти, без подключения к проектной БД.
const db = new PGlite();
const checks = [];
const mark = (name, actual, expected) => {
  assert.deepEqual(actual, expected, name);
  checks.push({ name, result: 'PASS', actual });
};
try {
  const version = (await db.query('SELECT version()')).rows[0].version;
  const sql = fs.readFileSync(new URL('../03-lecture/assets/create-table-lab.sql', import.meta.url), 'utf8');
  const results = await db.exec(sql);
  mark('После CREATE таблица пуста', results[1].rows.length, 0);
  mark('После INSERT одна строка', results[3].rows.length, 1);
  mark('Ведущие нули кода сотрудника сохранены', results[3].rows[0].employee_code, '000123');
  mark('Дата, признак и точное число записаны', [results[3].rows[0].checked_on.toISOString().slice(0, 10), results[3].rows[0].is_flagged, results[3].rows[0].risk_score], ['2026-12-09', true, '12.50']);
  mark('Имена, порядок и типы шести колонок', results[4].rows.map(r => [r.column_name, r.data_type]), [
    ['check_id', 'integer'], ['employee_code', 'character varying'], ['checked_on', 'date'],
    ['is_flagged', 'boolean'], ['risk_score', 'numeric'], ['analyst_note', 'text']
  ]);
  mark('Длина кода сотрудника и параметры numeric', results[5].rows.map(r => [r.column_name, r.character_maximum_length, r.numeric_precision, r.numeric_scale]), [['employee_code', 20, null, null], ['risk_score', null, 5, 2]]);
  await db.exec('CREATE TABLE IF NOT EXISTS public.compliance_check_results_l72 (check_id text);');
  const afterSkip = (await db.query("SELECT column_name, data_type FROM information_schema.columns WHERE table_schema='public' AND table_name='compliance_check_results_l72' ORDER BY ordinal_position")).rows;
  mark('IF NOT EXISTS не заменил определение', [afterSkip.length, afterSkip[0].data_type], [6, 'integer']);
  mark('numeric(5,2) округляет лишний дробный разряд', (await db.query('SELECT 12.345::numeric(5,2) AS value')).rows[0].value, '12.35');
  let overflowCode = null;
  try { await db.query('SELECT 1250.50::numeric(5,2)'); } catch (e) { overflowCode = e.code; }
  mark('numeric(5,2) отвергает переполнение целой части', overflowCode, '22003');
  let duplicateCode = null;
  try { await db.exec('CREATE TABLE public.compliance_check_results_l72 (check_id integer);'); } catch (e) { duplicateCode = e.code; }
  mark('Обычный повторный CREATE сообщает существующий объект', duplicateCode, '42P07');
  let syntaxCode = null;
  try { await db.exec('CREATE TABLE public.example_l72 (check_id integer employee_code varchar(20));'); } catch (e) { syntaxCode = e.code; }
  mark('Пропущенная запятая вызывает синтаксическую ошибку', syntaxCode, '42601');
  const report = {
    status: 'PASS', runtime: version,
    limitation: 'Выполнено в PGlite 0.6.2 (PostgreSQL 19 WASM), а не в отдельном сервере PostgreSQL 18. Семантика сверена с официальной документацией PostgreSQL 18. Проверка рендера Mermaid выполняется оркестратором во вьюере.',
    checks
  };
  fs.writeFileSync(new URL('sql-verification.json', import.meta.url), JSON.stringify(report, null, 2) + '\n', 'utf8');
  console.log(JSON.stringify({ status: report.status, runtime: version, checks: checks.length }));
} finally {
  await db.close();
}
