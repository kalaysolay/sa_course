import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLecturePackageFormat } from '../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../src/pipelinePolicy.mjs';

const runDir = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(runDir, '../..');
const read = rel => fs.readFileSync(path.join(runDir, rel), 'utf8');
const json = rel => JSON.parse(read(rel));
const errors = [];
const check = (ok, message) => { if (!ok) errors.push(message); };
const brief = json('01-brief/lesson-brief-final.json');
const passport = json('00-input/topic-passport.json');
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
check(read('01-brief/lesson-brief-final.json').length < 6000, 'Brief exceeds lean limit');
check(read('02-research/source-pack.md').length < 5000, 'Source pack exceeds lean limit');
const lecturePath = process.argv[2] || '03-lecture/draft-v1.md';
const lecture = read(lecturePath);
errors.push(...validateLecturePackageFormat(lecture, passport).map(x => x.id));
check(lecture.length >= 1000, 'Lecture too short');
check(lecture.includes('Compliance'), 'Missing Compliance case');
check(lecture.includes('## Использованные источники'), 'Missing sources section');
for (const phrase of brief.mustCover) check(lecture.toLowerCase().includes(phrase.toLowerCase()), `Missing mustCover: ${phrase}`);
for (const match of lecture.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
  if (/^(https?:|#)/.test(match[1])) continue;
  const target = path.resolve(runDir, path.dirname(lecturePath), match[1].split('#')[0]);
  check(target.startsWith(runDir + path.sep) && fs.existsSync(target), `Missing or external local link: ${match[1]}`);
}
const assessmentPath = path.join(runDir, '04-assessment/draft.json');
let assessmentReview = null;
if (fs.existsSync(assessmentPath)) {
  const assessment = json('04-assessment/draft.json');
  validateBySchemaName(root, 'assessment.schema.json', assessment);
  assessmentReview = deterministicAssessmentReview(brief, assessment);
  errors.push(...assessmentReview.issues.map(x => x.id));
  const ids = new Set();
  const loIds = new Set(brief.learningOutcomes.map(x => x.id));
  check(assessment.topicId === passport.id, 'Wrong assessment topic');
  check(assessment.items.length > 0 && assessment.items.length <= 9, 'Unexpected item count');
  const exercises = read('04-assessment/exercises.md');
  const answers = read('04-assessment/answers.md');
  for (const item of assessment.items) {
    check(item.id && !ids.has(item.id), `Duplicate or missing item ID: ${item.id}`);
    ids.add(item.id);
    check(item.question && item.explanation && item.expectedResult, `Incomplete answer for ${item.id}`);
    check(item.acceptanceCriteria?.length > 0, `Missing criteria for ${item.id}`);
    check(item.learningOutcomes?.length > 0 && item.learningOutcomes.every(id => loIds.has(id)), `Unknown LO for ${item.id}`);
    check(exercises.includes(item.id) && answers.includes(item.id), `Markdown item missing: ${item.id}`);
    if (item.options) {
      const options = new Set(item.options.map(x => x.id));
      check(options.size === item.options.length, `Duplicate options for ${item.id}`);
      check(item.correct?.length > 0 && item.correct.every(id => options.has(id)), `Invalid correct option for ${item.id}`);
      if (item.type === 'single_choice') check(item.correct?.length === 1, `Single choice has multiple keys: ${item.id}`);
    }
  }
}
const report = { lecturePath, status: errors.length ? 'FAILED' : 'PASSED', errors, assessmentReview };
fs.writeFileSync(path.join(runDir, 'quality-check.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
if (errors.length) process.exitCode = 1;
