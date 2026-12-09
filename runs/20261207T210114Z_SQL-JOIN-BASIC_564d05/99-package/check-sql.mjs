import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { fileURLToPath } from 'node:url';

// Проверяем строки примеров на точном учебном наборе из утверждённого brief.
// SQLite здесь проверяет результаты переносимых SELECT, а не особенности PostgreSQL.
const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const brief = JSON.parse(fs.readFileSync(path.join(runDir, '01-brief/lesson-brief-final.json'), 'utf8'));
const db = new DatabaseSync(':memory:');
db.exec('CREATE TABLE requests (request_id INTEGER PRIMARY KEY, employee_name TEXT NOT NULL); CREATE TABLE checks (check_id INTEGER PRIMARY KEY, request_id INTEGER NOT NULL REFERENCES requests(request_id), result TEXT);');
for (const row of brief.projectUsage.dataset.requests) db.prepare('INSERT INTO requests VALUES (?, ?)').run(row.request_id, row.employee_name);
for (const row of brief.projectUsage.dataset.checks) db.prepare('INSERT INTO checks VALUES (?, ?, ?)').run(row.check_id, row.request_id, row.result);
const report = { engine: 'node:sqlite; portable SELECT result verification', dataset: brief.projectUsage.dataset, files: [] };
for (const relative of process.argv.slice(2)) {
  const markdown = fs.readFileSync(path.join(runDir, relative), 'utf8');
  const entries = [];
  for (const [index, match] of [...markdown.matchAll(/^```sql\s*\r?\n([\s\S]*?)^```/gm)].entries()) {
    const query = match[1].trim();
    if (!/^\s*(?:--[^\n]*\n\s*)*SELECT\b/i.test(query)) { entries.push({ block: index + 1, skipped: true, reason: 'Not a SELECT block' }); continue; }
    try { entries.push({ block: index + 1, query, rows: db.prepare(query).all() }); }
    catch (error) { entries.push({ block: index + 1, query, error: error.message }); }
  }
  report.files.push({ file: relative, queries: entries });
}
db.close();
fs.writeFileSync(path.join(runDir, '99-package/sql-execution-report.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
if (report.files.some(file => file.queries.some(query => query.error))) process.exitCode = 1;
