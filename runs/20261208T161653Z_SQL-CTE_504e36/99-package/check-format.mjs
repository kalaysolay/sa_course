import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';

const run = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(run, '../..');
const stage = process.argv[2] === 'final' ? 'final' : 'draft-v1';
const readJson = file => JSON.parse(fs.readFileSync(path.join(run, file), 'utf8'));
const brief = readJson('01-brief/lesson-brief-final.json');
const passport = readJson('00-input/topic-passport.json');
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
const file = path.join(run, '03-lecture', `${stage}.md`);
const lecture = fs.readFileSync(file, 'utf8');
const issues = validateLecturePackageFormat(lecture, passport);
for (const term of brief.mustCover) {
  if (!lecture.toLowerCase().includes(term.toLowerCase())) issues.push({ term, error: 'mustCover missing' });
}
for (const match of lecture.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
  const target = match[1];
  if (/^(https?:|mailto:|#)/.test(target)) continue;
  if (!fs.existsSync(path.resolve(path.dirname(file), target.split('#')[0]))) issues.push({ target, error: 'local target missing' });
}
if (!/^```mermaid\s*$/m.test(lecture)) issues.push({ error: 'visual model missing' });
if (!lecture.includes('Compliance')) issues.push({ error: 'case missing' });
const report = { stage, verdict: issues.length ? 'REJECTED' : 'APPROVED', briefSchema: 'APPROVED', chars: lecture.length, issues };
fs.writeFileSync(path.join(run, '99-package', `format-${stage}.json`), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
if (issues.length) process.exitCode = 1;
