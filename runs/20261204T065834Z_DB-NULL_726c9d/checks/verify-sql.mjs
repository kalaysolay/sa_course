import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';

// Выполняем учебные SQL-блоки в отдельном временном PostgreSQL, без рабочих данных.
const runDir = path.resolve(import.meta.dirname, '..');
const docker = 'C:/Users/homepc/AppData/Local/Programs/DockerDesktop/resources/bin/docker.exe';
const files = process.argv.slice(2);
if (!files.length) throw new Error('Укажите Markdown-файлы для проверки.');
const results = [];
for (const file of files) {
  const source = fs.readFileSync(file, 'utf8');
  let block = 0;
  for (const match of source.matchAll(/^```sql\r?\n([\s\S]*?)^```/gm)) {
    block += 1;
    const sql = match[1];
    const result = spawnSync(docker, ['exec', '-i', 'lesson49-null-check', 'psql', '-X', '-U', 'postgres', '-v', 'ON_ERROR_STOP=1', '-P', 'null=[NULL]', '-A', '-F', '|'], { input: sql, encoding: 'utf8' });
    results.push({ file: path.relative(runDir, path.resolve(file)), block, exitCode: result.status, stdout: result.stdout?.trim(), stderr: result.stderr?.trim(), launchError: result.error?.message });
  }
}
fs.writeFileSync(path.join(runDir, 'checks/sql-results.json'), JSON.stringify({ database: 'PostgreSQL 16.15', results }, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(results, null, 2));
