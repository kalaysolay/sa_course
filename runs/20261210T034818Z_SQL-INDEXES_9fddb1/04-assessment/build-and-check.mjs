import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const dir = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(dir, '../../..');
const assessment = JSON.parse(fs.readFileSync(path.join(dir, 'draft.json'), 'utf8'));
const brief = JSON.parse(fs.readFileSync(path.join(dir, '../01-brief/lesson-brief-final.json'), 'utf8'));
validateBySchemaName(root, 'assessment.schema.json', assessment);

// Проверяем пригодность каждого задания для самостоятельной проверки и связь с LO.
if (assessment.items.length > 9) throw new Error('Превышен лимит 9 заданий.');
const ids = assessment.items.map(item => item.id);
if (new Set(ids).size !== ids.length) throw new Error('Повторяющиеся идентификаторы заданий.');
const loIds = new Set(brief.learningOutcomes.map(lo => lo.id));
for (const item of assessment.items) {
  for (const field of ['id', 'type', 'title', 'prompt', 'answer', 'explanation']) {
    if (typeof item[field] !== 'string' || !item[field].trim()) throw new Error(`${item.id}: отсутствует ${field}`);
  }
  if (!item.criteria?.length) throw new Error(`${item.id}: нет наблюдаемых критериев`);
  if (!item.learningOutcomes?.length || item.learningOutcomes.some(lo => !loIds.has(lo))) {
    throw new Error(`${item.id}: неверная привязка к LO`);
  }
}
const review = deterministicAssessmentReview(brief, assessment);
if (review.verdict !== 'APPROVED') throw new Error(JSON.stringify(review.issues));
if (JSON.stringify(review.coverage) !== JSON.stringify(assessment.coverage)) {
  throw new Error('Заявленная карта покрытия не совпадает с фактической.');
}

// Markdown строится из того же assessment, чтобы условия и ответы не расходились.
const exercises = [`# Практика 76. Индексы — концептуально`, '', assessment.instructions, '',
  'Для полного ответа выполните каждую часть условия. В открытых задачах обосновывайте решение; выбор индекса остаётся гипотезой до проверки.', ''];
const answers = [`# Ответы и критерии 76. Индексы — концептуально`, '', assessment.evaluation, ''];
for (const [index, item] of assessment.items.entries()) {
  const heading = `## ${index + 1}. ${item.title}`;
  let prompt = item.prompt;
  const sqlStart = prompt.indexOf('\n\nSELECT ');
  if (sqlStart >= 0) prompt = `${prompt.slice(0, sqlStart)}\n\n\`\`\`sql\n${prompt.slice(sqlStart + 2)}\n\`\`\``;
  exercises.push(heading, '', prompt, '');
  if (item.options) exercises.push(...item.options.map(option => `- ${option}`), '');
  exercises.push(`Проверяем: ${item.learningOutcomes.join(', ')}.`, '');
  answers.push(heading, '', `**Ориентир ответа.** ${item.answer}`, '', `**Почему.** ${item.explanation}`, '',
    '**Критерии зачёта:**', '', ...item.criteria.map(criterion => `- ${criterion}`), '');
}
answers.push('## Покрытие учебных целей', '', '| Цель | Что проверяется | Задания |', '| --- | --- | --- |');
for (const lo of brief.learningOutcomes) {
  answers.push(`| ${lo.id} | ${lo.text} | ${review.coverage[lo.id].join(', ')} |`);
}
answers.push('', 'Все задания — учебные материалы пакета. Канонические проектные документы в этой практике не создаются и не меняются.', '');
fs.writeFileSync(path.join(dir, 'exercises.md'), exercises.join('\n'), 'utf8');
fs.writeFileSync(path.join(dir, 'answers.md'), answers.join('\n'), 'utf8');

for (const [name, text] of [['exercises.md', exercises.join('\n')], ['answers.md', answers.join('\n')]]) {
  if ((text.match(/^```/gm) || []).length % 2) throw new Error(`${name}: незакрытый code fence`);
  if ((text.match(/^## \d+\./gm) || []).length !== assessment.items.length) throw new Error(`${name}: число заданий не совпадает`);
}
const selfCheck = {
  ...review,
  schema: 'PASS',
  itemCount: assessment.items.length,
  checks: {
    uniqueIds: 'PASS',
    answersExplanationsCriteria: 'PASS',
    validLearningOutcomeReferences: 'PASS',
    declaredCoverageMatchesItems: 'PASS',
    markdownFencesAndItemCount: 'PASS',
    frictionCase: 'A9: конкретизация сведений, ответственный и срок',
    databaseExecutionRequired: false
  }
};
fs.writeFileSync(path.join(dir, 'self-check.json'), `${JSON.stringify(selfCheck, null, 2)}\n`, 'utf8');
console.log(JSON.stringify(selfCheck, null, 2));
