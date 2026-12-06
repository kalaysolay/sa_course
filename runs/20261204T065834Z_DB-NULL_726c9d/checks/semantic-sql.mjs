import fs from 'node:fs';
import { spawnSync } from 'node:child_process';

const docker = 'C:/Users/homepc/AppData/Local/Programs/DockerDesktop/resources/bin/docker.exe';
const cases = [
  // Проверяем всю таблицу логики, включая отрицание UNKNOWN.
  { name: 'three-valued-logic', sql: 'SELECT TRUE AND NULL, FALSE AND NULL, TRUE OR NULL, FALSE OR NULL, NOT CAST(NULL AS BOOLEAN);', expected: '[NULL]|f|t|[NULL]|[NULL]' },
  // Подстановка нуля меняет знаменатель среднего: неизвестное не считается нулём.
  { name: 'average-denominator', sql: 'SELECT AVG(amount), AVG(COALESCE(amount,0)) FROM (VALUES (100::numeric(12,2)),(200::numeric(12,2)),(NULL::numeric(12,2))) AS raw(amount);', expected: '150.0000000000000000|100.0000000000000000' },
  // CHECK сам не запрещает NULL; NaN может пройти проверку положительности.
  { name: 'check-null-and-nan', sql: "BEGIN; CREATE TEMP TABLE null_check(amount NUMERIC(12,2) CHECK(amount>0)) ON COMMIT DROP; INSERT INTO null_check VALUES(NULL),('NaN'); SELECT COUNT(*) FROM null_check; COMMIT;", expected: '2' },
  // NOT NULL отклоняет отсутствие: намеренная ошибка отдельно от успешных примеров.
  { name: 'not-null-rejects-null', sql: 'CREATE TEMP TABLE required_amount(amount NUMERIC(12,2) NOT NULL); INSERT INTO required_amount VALUES(NULL);', error: '23502' },
  // Пустая строка удовлетворяет NOT NULL; это другая проверка качества поля.
  { name: 'not-null-allows-empty-text', sql: "CREATE TEMP TABLE required_comment(comment TEXT NOT NULL); INSERT INTO required_comment VALUES(''); SELECT length(comment) FROM required_comment;", expected: '0' },
  // Заданная точность NUMERIC не позволяет записать infinity.
  { name: 'numeric-precision-rejects-infinity', sql: "SELECT 'Infinity'::NUMERIC(12,2);", error: '22003' }
];
const results = cases.map(test => {
  const run = spawnSync(docker, ['exec', '-i', 'lesson49-null-check', 'psql', '-X', '-U', 'postgres', '-v', 'ON_ERROR_STOP=1', '-v', 'VERBOSITY=verbose', '-P', 'null=[NULL]', '-Atq'], { input: test.sql, encoding: 'utf8' });
  const stdout = run.stdout.trim();
  const stderr = run.stderr.trim();
  return { name: test.name, pass: test.error ? run.status !== 0 && stderr.includes(test.error) : run.status === 0 && stdout === test.expected, exitCode: run.status, stdout, stderr };
});
fs.writeFileSync(new URL('./semantic-sql-results.json', import.meta.url), JSON.stringify({database:'PostgreSQL 16.15',results}, null, 2)+'\n', 'utf8');
console.log(JSON.stringify(results, null, 2));
process.exitCode = results.every(test => test.pass) ? 0 : 1;
