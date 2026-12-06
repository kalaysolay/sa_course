import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const assessmentDir = path.dirname(fileURLToPath(import.meta.url));
const runDir = path.dirname(assessmentDir);
const rootDir = path.resolve(runDir, '../..');
const assessment = JSON.parse(fs.readFileSync(path.join(assessmentDir, 'draft.json'), 'utf8'));
const brief = JSON.parse(fs.readFileSync(path.join(runDir, '01-brief/lesson-brief-final.json'), 'utf8'));
validateBySchemaName(rootDir, 'assessment.schema.json', assessment);

const exercises = ['# Практика 92. Traceability', '', assessment.title, '', `Ориентир по времени — ${assessment.estimatedMinutes} минут. Сначала выполните задания самостоятельно, затем откройте ответы.`, ''];
exercises.push(...assessment.instructions.map(text => `- ${text}`), '', '## Исходные данные', '', assessment.caseData.intro, '');
for (const [kind, heading] of [['Источник', 'Источники'], ['Требование', 'Требования'], ['Элемент решения', 'Элементы решения'], ['Проверка', 'Проверки']]) {
  exercises.push(`### ${heading}`, '');
  exercises.push(...assessment.caseData.artifacts.filter(item => item.kind === kind).map(item => `- **${item.id} ${item.version}.** ${item.text}`), '');
}
exercises.push('### Подтверждения и ограничения', '', ...assessment.caseData.evidence.map(text => `- ${text}`), '');
for (const [index, item] of assessment.items.entries()) {
  exercises.push(`## ${index + 1}. ${item.title}`, '', item.prompt, '');
  if (item.options) exercises.push(...item.options.map(option => `- **${option.id}.** ${option.text}`), '');
}
exercises.push('После выполнения сравните ход рассуждения с [ответами и критериями](answers.md). Совпадение текста не требуется: важно обоснование связей и сохранение неопределённости там, где данных недостаточно.', '');

const answers = ['# Ответы к практике 92. Traceability', '', 'Ниже приведены образцы решений. В открытых заданиях допустимы другие формулировки, порядок действий и форма матрицы, если соблюдены условия и наблюдаемые критерии. Все данные остаются учебными.', ''];
for (const [index, item] of assessment.items.entries()) {
  answers.push(`## ${index + 1}. ${item.title}`, '', item.modelAnswer, '', `**Почему так.** ${item.explanation}`, '', '**Критерии самопроверки:**', '', ...item.acceptanceCriteria.map(text => `- ${text}`), '');
}
answers.push('## Карта результатов обучения', '', '| Результат | Проверяется заданиями |', '| --- | --- |');
for (const lo of brief.learningOutcomes) answers.push(`| ${lo.id}: ${lo.text} | ${assessment.selfCheck.coverage[lo.id].map(id => id.replace('A', '')).join(', ')} |`);
answers.push('', 'Проектные задания — 3, 4 и 5. Матрица используется как учебный пример внутри пакета, без изменения канонической документации Compliance.', '');

fs.writeFileSync(path.join(assessmentDir, 'exercises.md'), exercises.join('\n'), 'utf8');
fs.writeFileSync(path.join(assessmentDir, 'answers.md'), answers.join('\n'), 'utf8');
const review = deterministicAssessmentReview(brief, assessment);
const itemIds = assessment.items.map(item => item.id);
const projectCaseCount = assessment.items.filter(item => item.type === 'project_case').length;
const localChecks = {
  schemaRequiredFields: 'PASSED',
  itemCount: assessment.items.length,
  expectedItemCount: brief.assessmentRequirements.itemCount,
  uniqueItemIds: new Set(itemIds).size === itemIds.length,
  projectCaseCount,
  requiredProjectCaseCount: brief.assessmentRequirements.projectCaseItems,
  everyItemHasAnswerExplanationAndCriteria: assessment.items.every(item => item.modelAnswer && item.explanation && item.acceptanceCriteria?.length),
  unknownLearningOutcomeIds: [...new Set(assessment.items.flatMap(item => item.learningOutcomes))].filter(id => !brief.learningOutcomes.some(lo => lo.id === id)),
  selfCheckCoverageMatches: brief.learningOutcomes.every(lo => JSON.stringify(review.coverage[lo.id]) === JSON.stringify(assessment.selfCheck.coverage[lo.id])),
  markdownFencesBalanced: [exercises.join('\n'), answers.join('\n')].every(text => (text.match(/^```/gm) || []).length % 2 === 0)
};
const passed = review.verdict === 'APPROVED'
  && localChecks.itemCount === localChecks.expectedItemCount
  && localChecks.uniqueItemIds
  && projectCaseCount >= localChecks.requiredProjectCaseCount
  && localChecks.everyItemHasAnswerExplanationAndCriteria
  && !localChecks.unknownLearningOutcomeIds.length
  && localChecks.selfCheckCoverageMatches
  && localChecks.markdownFencesBalanced;
review.localChecks = localChecks;
fs.writeFileSync(path.join(assessmentDir, 'review.json'), JSON.stringify(review, null, 2) + '\n', 'utf8');
console.log(JSON.stringify({ verdict: passed ? 'PASSED' : 'FAILED', coverage: review.coverage, localChecks, exercisesChars: exercises.join('\n').length, answersChars: answers.join('\n').length }, null, 2));
if (!passed) process.exitCode = 1;
