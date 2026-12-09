import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const root = path.resolve(runDir, '../..');
const read = file => JSON.parse(fs.readFileSync(path.join(runDir, file), 'utf8'));
const topic = read('00-input/topic-passport.json');
const brief = read('01-brief/lesson-brief-final.json');
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
const lectureFile = process.argv[2] || '03-lecture/draft-v1.md';
const lecture = fs.readFileSync(path.join(runDir, lectureFile), 'utf8');
const issues = validateLecturePackageFormat(lecture, topic);
for (const word of brief.mustCover || []) {
  if (!lecture.toLowerCase().includes(word.toLowerCase())) issues.push({ problem: `Missing mustCover: ${word}` });
}
for (const match of lecture.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
  const href = match[1].split(/\s+"/)[0];
  if (/^(https?:|mailto:|#)/.test(href)) continue;
  const target = path.resolve(runDir, path.dirname(lectureFile), decodeURIComponent(href.split('#')[0]));
  if (!fs.existsSync(target)) issues.push({ problem: `Missing local target: ${href}` });
}
if (!lecture.includes('Compliance')) issues.push({ problem: 'Missing Compliance case' });
if (!/```mermaid\s/.test(lecture)) issues.push({ problem: 'Missing visual model' });
const assessmentPath = path.join(runDir, '04-assessment/draft.json');
let assessment = null;
if (fs.existsSync(assessmentPath)) {
  const draft = read('04-assessment/draft.json');
  validateBySchemaName(root, 'assessment.schema.json', draft);
  assessment = deterministicAssessmentReview(brief, draft);
  issues.push(...assessment.issues);
}
const report = { lectureFile, briefSchema: 'APPROVED', formatAndLinks: issues.length ? 'REJECTED' : 'APPROVED', assessment, issues };
fs.writeFileSync(path.join(runDir, '99-package', lectureFile.includes('final') ? 'preflight-final.json' : 'preflight-draft.json'), JSON.stringify(report, null, 2) + '\n');
console.log(JSON.stringify(report, null, 2));
if (issues.length) process.exitCode = 1;
