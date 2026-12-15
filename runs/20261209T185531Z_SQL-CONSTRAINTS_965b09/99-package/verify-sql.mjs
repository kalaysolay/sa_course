import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

// Проверяем учебный стенд и заявленные ошибки в одном соединении с откатом.
const here = path.dirname(fileURLToPath(import.meta.url));
const lab = fs.readFileSync(path.join(here, '../03-lecture/assets/constraints-lab.sql'), 'utf8');
const setup = lab.slice(0, lab.indexOf('\nROLLBACK;'));
const failures = [
  ['duplicate-registration', "INSERT INTO gift_declarations (declaration_id, registration_no, employee_id, description, amount) VALUES (103, 'G-2026-001', 10, 'test', 1000)", '23505', 'uq_gifts_registration_no'],
  ['missing-employee', "INSERT INTO gift_declarations (declaration_id, registration_no, employee_id, description, amount) VALUES (103, 'G-2026-003', 999, 'test', 1000)", '23503', 'fk_gifts_employee'],
  ['negative-amount', 'UPDATE gift_declarations SET amount = -0.01 WHERE declaration_id = 101', '23514', 'ck_gifts_amount'],
  ['explicit-null-status', 'UPDATE gift_declarations SET status = NULL WHERE declaration_id = 101', '23502', null],
  ['invalid-status', "UPDATE gift_declarations SET status = 'lost' WHERE declaration_id = 101", '23514', 'ck_gifts_status'],
  ['pk-does-not-generate-id', "INSERT INTO employees (full_name, email) VALUES ('test', 'test@example.org')", '23502', null]
];
const checks = failures.map(([label, query, state, constraint]) => `
DO $verify$
DECLARE actual_constraint text;
BEGIN
  BEGIN
    ${query};
  EXCEPTION WHEN SQLSTATE '${state}' THEN
    GET STACKED DIAGNOSTICS actual_constraint = CONSTRAINT_NAME;
    ${constraint ? `IF actual_constraint <> '${constraint}' THEN RAISE EXCEPTION 'Unexpected constraint: %', actual_constraint; END IF;` : ''}
    RAISE NOTICE 'PASS ${label}';
    RETURN;
  END;
  RAISE EXCEPTION 'Expected rejection: ${label}';
END;
$verify$;`).join('\n');
const semantics = `
CREATE TEMP TABLE null_probe (amount numeric CHECK (amount >= 0), code text UNIQUE, label text NOT NULL);
INSERT INTO null_probe VALUES (NULL, NULL, ''), (NULL, NULL, 'ok');
DO $verify$
BEGIN
  IF (SELECT count(*) FROM null_probe) <> 2 THEN RAISE EXCEPTION 'NULL semantics mismatch'; END IF;
  IF (SELECT amount FROM gift_declarations WHERE declaration_id = 101) <> 5000 THEN RAISE EXCEPTION 'Rejected UPDATE changed amount'; END IF;
  IF (SELECT status FROM gift_declarations WHERE declaration_id = 101) <> 'registered' THEN RAISE EXCEPTION 'DEFAULT mismatch'; END IF;
  IF (SELECT count(*) FROM gift_declarations WHERE reviewer_id IS NULL AND external_ref IS NULL) <> 2 THEN RAISE EXCEPTION 'Nullable FK/UNIQUE mismatch'; END IF;
  RAISE NOTICE 'PASS CHECK NULL, UNIQUE NULL, NOT NULL empty string, DEFAULT, nullable FK, rejected UPDATE';
END;
$verify$;
ROLLBACK;
`;
const result = spawnSync('docker', ['exec', '-i', 'analystgym-pg', 'psql', '-X', '-U', 'analystgym', '-d', 'analystgym', '-v', 'ON_ERROR_STOP=1'], {input: setup + checks + semantics, encoding: 'utf8'});
const report = `PostgreSQL 16.15; TEMP tables; BEGIN/ROLLBACK\n${result.stdout || ''}${result.stderr || ''}Exit: ${result.status}\n`;
fs.writeFileSync(path.join(here, 'sql-validation.txt'), report, 'utf8');
process.stdout.write(report);
if (result.error) throw result.error;
process.exitCode = result.status ?? 1;
