import fs from 'node:fs';
import path from 'node:path';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';

// До смыслового ревью проверяем контракт, покрытие обязательных тем и переносимость ссылок.
const runDir = path.resolve(import.meta.dirname, '..');
const root = path.resolve(runDir, '../..');
const read = relative => JSON.parse(fs.readFileSync(path.join(runDir, relative), 'utf8'));
const brief = read('01-brief/lesson-brief-final.json');
const passport = read('00-input/topic-passport.json');
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
const lecturePath = process.argv[2] || '03-lecture/draft-v1.md';
const lecture = fs.readFileSync(path.join(runDir, lecturePath), 'utf8');
const issues = validateLecturePackageFormat(lecture, passport);
for (const item of brief.mustCover) {
  if (!lecture.toLowerCase().includes(item.toLowerCase())) issues.push({ id: 'MUST-COVER', missing: item });
}
if (!lecture.includes('Compliance')) issues.push({ id: 'COMPLIANCE-MISSING' });
if (!/^```mermaid\s*$/m.test(lecture)) issues.push({ id: 'VISUAL-MISSING' });
for (const match of lecture.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
  if (/^https?:\/\//.test(match[1]) || match[1].startsWith('#')) continue;
  if (!fs.existsSync(path.resolve(runDir, '03-lecture', match[1]))) issues.push({ id: 'LOCAL-LINK-MISSING', target: match[1] });
}
const result = { stage: 'before-semantic-review', artifact: lecturePath, verdict: issues.length ? 'REJECTED' : 'APPROVED', issues, lectureChars: lecture.length, briefChars: fs.readFileSync(path.join(runDir, '01-brief/lesson-brief-final.json'), 'utf8').length };
const reviewDir = lecturePath.includes('v2') ? 'review-v2' : 'review-v1';
fs.mkdirSync(path.join(runDir, '03-lecture', reviewDir), { recursive: true });
fs.writeFileSync(path.join(runDir, '03-lecture', reviewDir, 'preflight.json'), JSON.stringify(result, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(result, null, 2));
process.exitCode = issues.length ? 1 : 0;
