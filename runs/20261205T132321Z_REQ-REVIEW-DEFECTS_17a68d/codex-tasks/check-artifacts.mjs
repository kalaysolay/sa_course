import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const run = fileURLToPath(new URL('../', import.meta.url));
const root = path.resolve(run, '../..');
const readJson = file => JSON.parse(fs.readFileSync(path.join(run, file), 'utf8'));
const brief = readJson('01-brief/lesson-brief-final.json');
const topic = readJson('00-input/topic-passport.json');
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
const finalPass = process.argv.includes('--final');
const lecturePath = finalPass ? '03-lecture/final.md' : '03-lecture/draft-v1.md';
const lecture = fs.readFileSync(path.join(run, lecturePath), 'utf8');
const issues = validateLecturePackageFormat(lecture, topic);
for (const marker of brief.mustCover) {
  if (!lecture.toLowerCase().includes(marker.toLowerCase())) issues.push({ kind: 'missing_coverage', marker });
}
for (const match of lecture.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
  const href = match[1];
  if (/^(https?:|mailto:|#)/i.test(href)) continue;
  if (!fs.existsSync(path.resolve(path.dirname(path.join(run, lecturePath)), href.split('#')[0]))) {
    issues.push({ kind: 'missing_local_link', href });
  }
}
if (lecture.length < 1000 || !lecture.includes('Compliance')) issues.push({kind: 'lecture_quality_gate'});
let assessmentReview;
if (finalPass) {
  const assessment = readJson('04-assessment/draft.json');
  validateBySchemaName(root, 'assessment.schema.json', assessment);
  assessmentReview = deterministicAssessmentReview(brief, assessment);
  issues.push(...assessmentReview.issues);
}
const report = { artifact: lecturePath, verdict: issues.length ? 'REJECTED' : 'APPROVED', issues,
  lectureChars: lecture.length, assessmentReview };
const reportPath = path.join(run, finalPass ? '99-package/deterministic-checks.json' : '03-lecture/pre-review-checks.json');
fs.mkdirSync(path.dirname(reportPath), { recursive: true });
fs.writeFileSync(reportPath, JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
if (issues.length) process.exitCode = 1;
