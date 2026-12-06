import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const reportDir = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(reportDir, '../../..');
const run = path.dirname(reportDir);
const output = path.join(root, 'output/M07/SQL-WHERE');
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'));
const manifest = read(path.join(output, 'lesson-manifest.json'));
const brief = read(path.join(run, '01-brief/lesson-brief-final.json'));
const assessment = read(path.join(run, '04-assessment/draft.json'));
const topic = read(path.join(run, '00-input/topic-passport.json'));
assert.equal(manifest.runId, path.basename(run));
assert.equal(manifest.status, 'COMPLETED');
assert.deepEqual(manifest.projectChanges, []);
validateBySchemaName(root, 'lesson-manifest.schema.json', manifest);
validateBySchemaName(root, 'assessment.schema.json', assessment);
assert.equal(deterministicAssessmentReview(brief, assessment).verdict, 'APPROVED');

const links = [];
for (const relative of Object.values(manifest.files)) {
  const absolute = path.join(output, relative);
  assert.ok(fs.existsSync(absolute), relative);
  const markdown = fs.readFileSync(absolute, 'utf8');
  assert.ok(markdown.trim().length > 0, relative);
  assert.ok(!markdown.includes('\uFFFD'), `UTF-8 replacement character: ${relative}`);
  assert.equal((markdown.match(/^```/gm) || []).length % 2, 0, `Unclosed code fence: ${relative}`);
  for (const match of markdown.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
    const target = match[1];
    if (/^(https?:|mailto:|#)/i.test(target)) continue;
    const local = target.split('#')[0];
    const resolved = path.resolve(path.dirname(absolute), local);
    assert.ok(resolved.startsWith(output + path.sep), `Link leaves package: ${target}`);
    assert.ok(fs.existsSync(resolved), `Missing link: ${relative} -> ${target}`);
    links.push({ file: relative, target });
  }
}
const lecture = fs.readFileSync(path.join(output, manifest.files.lecture), 'utf8');
assert.deepEqual(validateLecturePackageFormat(lecture, topic), []);
assert.equal(lecture, fs.readFileSync(path.join(run, '03-lecture/final.md'), 'utf8'));
assert.ok(lecture.includes('```mermaid'));
assert.ok(brief.mustCover.every(term => lecture.toLowerCase().includes(term.toLowerCase())));
assert.equal(assessment.items.length, 9);
for (const item of assessment.items) {
  assert.ok(item.learningOutcomes?.length, item.id);
  assert.ok(item.explanation?.trim(), `Missing explanation: ${item.id}`);
}
const report = {
  status: 'PASS',
  runId: manifest.runId,
  output,
  files: Object.values(manifest.files),
  assessmentItems: assessment.items.length,
  coverage: deterministicAssessmentReview(brief, assessment).coverage,
  localLinks: links,
  reviews: manifest.reviews,
  visualCheck: 'Performed separately in the course viewer.'
};
fs.writeFileSync(path.join(reportDir, 'package-verification.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
