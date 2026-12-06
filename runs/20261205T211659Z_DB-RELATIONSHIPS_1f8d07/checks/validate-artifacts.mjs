import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(runDir, '../..');
const read = name => fs.readFileSync(path.join(runDir, name), 'utf8');
const brief = JSON.parse(read('01-brief/lesson-brief-final.json'));
const lectureFile = process.argv[2] || '03-lecture/draft-v1.md';
const lecture = read(lectureFile);
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
const issues = validateLecturePackageFormat(lecture, { course_order: 52, title: brief.title });
for (const token of brief.mustCover || []) {
  if (!lecture.toLowerCase().includes(token.toLowerCase())) issues.push({problem: `Missing mustCover: ${token}`});
}
for (const match of lecture.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
  const target = match[1].split('#')[0];
  if (!target || /^(https?:|mailto:)/i.test(target)) continue;
  if (!fs.existsSync(path.resolve(path.dirname(path.join(runDir, lectureFile)), target))) issues.push({problem: `Missing local link: ${target}`});
}
if (!lecture.includes('Compliance')) issues.push({problem:'Missing Compliance case'});
if (!/```mermaid|!\[[^\]]*\]\(/.test(lecture)) issues.push({problem:'Missing visual model'});
if (fs.existsSync(path.join(runDir, '04-assessment/draft.json'))) {
  const assessment = JSON.parse(read('04-assessment/draft.json'));
  validateBySchemaName(root, 'assessment.schema.json', assessment);
  const review = deterministicAssessmentReview(brief, assessment);
  issues.push(...review.issues);
  if (new Set(assessment.items.map(item=>item.id)).size !== assessment.items.length) issues.push({problem:'Duplicate assessment IDs'});
  console.log(JSON.stringify({assessmentItems:assessment.items.length,coverage:review.coverage}));
}
console.log(JSON.stringify({lectureFile,lectureChars:lecture.length,issues}, null, 2));
if (issues.length) process.exitCode = 1;
