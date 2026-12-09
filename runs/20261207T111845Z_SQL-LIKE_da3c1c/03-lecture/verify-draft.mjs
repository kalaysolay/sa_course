import fs from 'node:fs';
import path from 'node:path';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';

const root = process.cwd();
const run = path.join(root, 'runs/20261207T111845Z_SQL-LIKE_da3c1c');
const brief = JSON.parse(fs.readFileSync(path.join(run, '01-brief/lesson-brief-final.json'), 'utf8'));
const lecture = fs.readFileSync(path.join(run, '03-lecture/draft-v1.md'), 'utf8');
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
const issues = validateLecturePackageFormat(lecture, { course_order: 59, title: 'LIKE' });
const missing = brief.mustCover.filter(anchor => !lecture.includes(anchor));
const report = {
  briefSchema: 'APPROVED',
  format: issues.length ? 'REJECTED' : 'APPROVED',
  issues,
  missingMustCover: missing,
  mermaidBlocks: (lecture.match(/^```mermaid/gm) || []).length,
  chars: lecture.length,
  firstHeading: lecture.split(/\r?\n/)[0]
};
fs.writeFileSync(path.join(run, '03-lecture/pre-review-checks.json'), `${JSON.stringify(report, null, 2)}\n`, 'utf8');
console.log(JSON.stringify(report, null, 2));
if (issues.length || missing.length) process.exitCode = 1;
