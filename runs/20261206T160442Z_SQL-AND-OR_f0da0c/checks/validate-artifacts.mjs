import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(runDir, '../..');
const read = relative => fs.readFileSync(path.join(runDir, relative), 'utf8');
const json = relative => JSON.parse(read(relative));
const topic = json('00-input/topic-passport.json');
const brief = json('01-brief/lesson-brief-final.json');
const lectureFile = process.argv[2] || '03-lecture/draft-v1.md';
const lecture = read(lectureFile);
const issues = [];

validateBySchemaName(root, 'lesson-brief.schema.json', brief);
if (brief.topicId !== topic.id) issues.push('brief.topicId differs from passport');
issues.push(...validateLecturePackageFormat(lecture, topic).map(issue => issue.id));
for (const term of brief.mustCover) {
  if (!lecture.toLowerCase().includes(term.toLowerCase())) issues.push(`Missing mustCover: ${term}`);
}
if (!lecture.includes('Compliance')) issues.push('Compliance case missing');
if (!/^## Использованные источники\s*$/m.test(lecture)) issues.push('Source section missing');
for (const match of lecture.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
  const href = match[1];
  if (/^(https?:|mailto:|#)/.test(href)) continue;
  const target = path.resolve(runDir, path.dirname(lectureFile), href.split('#')[0]);
  if (!fs.existsSync(target)) issues.push(`Missing local link: ${href}`);
}

let assessmentReview;
if (process.argv.includes('--assessment')) {
  const assessment = json('04-assessment/draft.json');
  validateBySchemaName(root, 'assessment.schema.json', assessment);
  if (assessment.topicId !== topic.id) issues.push('assessment.topicId differs from passport');
  if (!Array.isArray(assessment.items) || assessment.items.length === 0) issues.push('Empty assessment');
  const itemIds = assessment.items.map(item => item.id);
  if (new Set(itemIds).size !== itemIds.length) issues.push('Duplicate assessment item IDs');
  const loIds = new Set(brief.learningOutcomes.map(outcome => outcome.id));
  for (const item of assessment.items) {
    if (!item.id) issues.push('Assessment item without ID');
    for (const lo of item.learningOutcomes || []) {
      if (!loIds.has(lo)) issues.push(`${item.id}: unknown LO ${lo}`);
    }
  }
  assessmentReview = deterministicAssessmentReview(brief, assessment);
  issues.push(...assessmentReview.issues.map(issue => issue.id));
  for (const file of ['04-assessment/exercises.md', '04-assessment/answers.md']) {
    if (!read(file).trim()) issues.push(`Empty ${file}`);
  }
}
const result = { lectureFile, status: issues.length ? 'FAILED' : 'PASSED', issues, assessmentReview };
const reportName = process.argv.includes('--assessment') ? 'assessment-validation.json' : 'pre-review-validation.json';
fs.writeFileSync(path.join(runDir, 'checks', reportName), `${JSON.stringify(result, null, 2)}\n`, 'utf8');
console.log(JSON.stringify(result, null, 2));
if (issues.length) process.exitCode = 1;
