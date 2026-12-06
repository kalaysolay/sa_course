import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const stage = path.dirname(fileURLToPath(import.meta.url));
const run = path.dirname(stage);
const root = path.resolve(run, '../..');
const read = p => fs.readFileSync(p, 'utf8');
const json = p => JSON.parse(read(p));
const save = (p, value) => fs.writeFileSync(p, JSON.stringify(value, null, 2) + '\n', 'utf8');
const brief = json(path.join(run, '01-brief/lesson-brief-final.json'));
const previous = json(path.join(run, '00-input/previous-assessment.json'));
const added = json(path.join(stage, 'new-items.json'));
const assessment = { ...previous, items: [...previous.items, ...added] };
assessment.selfCheck = Object.fromEntries(brief.learningOutcomes.map(lo => [
  lo.id, assessment.items.filter(item => item.learningOutcomes.includes(lo.id)).map(item => item.id)
]));
assert.deepEqual(assessment.items.slice(0, 7), previous.items);
assert.equal(assessment.items.length, 9);
assert.equal(assessment.items.filter(item => item.type === 'project_case').length, 1);
assert.equal(assessment.items.find(item => item.type === 'project_case').id, 'Q7');
for (const item of assessment.items) {
  assert.ok(item.question && item.answer && item.explanation && item.criteria.length, item.id);
}
validateBySchemaName(root, 'assessment.schema.json', assessment);
const review = deterministicAssessmentReview(brief, assessment);
assert.equal(review.verdict, 'APPROVED');
save(path.join(stage, 'draft.json'), assessment);

let exercises = read(path.join(run, '00-input/previous-package/exercises.md'));
let answers = read(path.join(run, '00-input/previous-package/answers.md'));
for (const item of added) {
  exercises += `\n### ${item.id.slice(1)}. ${item.title}\n\n${item.question}\n`;
  answers += `\n### Задание ${item.id.slice(1)}\n\n${item.answer}\n\n${item.explanation}\n\nКритерии проверки:\n\n${item.criteria.map(c => '- ' + c).join('\n')}\n`;
}
answers += '\n## Покрытие результатов обучения\n\n| Результат | Задания |\n| --- | --- |\n';
answers += Object.entries(assessment.selfCheck).map(([lo, ids]) => `| ${lo} | ${ids.join(', ')} |`).join('\n') + '\n';
fs.writeFileSync(path.join(stage, 'exercises.md'), exercises, 'utf8');
fs.writeFileSync(path.join(stage, 'answers.md'), answers, 'utf8');
save(path.join(stage, 'review.json'), review);
save(path.join(stage, 'self-check.json'), {
  topicId: 'INT-SOAP', verdict: 'APPROVED', count: 9,
  originalItemsPreserved: 7, originalProjectCase: 'Q7',
  addedItems: ['Q8', 'Q9'], coverage: assessment.selfCheck,
  checks: ['schema', 'learning_outcome_coverage', 'project_case', 'answers_explanations_criteria', 'original_items_unchanged'],
  issues: []
});
console.log(JSON.stringify({count: assessment.items.length, originalItemsPreserved: 7, coverage: assessment.selfCheck, verdict: review.verdict}));
