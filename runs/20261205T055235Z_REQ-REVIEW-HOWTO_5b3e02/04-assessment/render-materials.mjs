import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = path.dirname(fileURLToPath(import.meta.url));
const assessment = JSON.parse(fs.readFileSync(path.join(dir, 'draft.json'), 'utf8'));
const bullet = values => values.map(value => `- ${value}`).join('\n');
const exercises = [`# ${assessment.title}`, assessment.instructions,
  'Сначала выполните задания без ответов. В открытых задачах важны основания решений и действия участников, а не совпадение с образцом слово в слово.'];
const answers = ['# Ответы к практике урока 89. Как проводить ревью',
  'Ниже приведены ориентиры для самопроверки. Другие формулировки допустимы, если соблюдены условия задачи и наблюдаемые критерии. Все правила и сроки остаются учебными.'];
for (const item of assessment.items) {
  exercises.push(`## ${item.id}. ${item.title}`, item.question);
  if (item.options) exercises.push(bullet(item.options.map(option => `**${option.id}.** ${option.text}`)));
  if (item.type === 'single_choice') {
    exercises.push('Кратко объясните, на каких сведениях основан выбранный ответ.');
  }
  answers.push(`## ${item.id}. ${item.title}`, `**Ориентир ответа.** ${item.expectedResult}`,
    `**Почему.** ${item.explanation}`, `**Критерии самопроверки:**\n\n${bullet(item.acceptanceCriteria)}`);
}
answers.push('## Покрытие целей урока',
  '| Цель | Что проверяется | Задания |\n| --- | --- | --- |\n' + [
    ['LO-1', 'Подготовка ревью и условия завершения'],
    ['LO-2', 'Сценарий, наблюдение и конкретное замечание'],
    ['LO-3', 'Разбор, основания решений и ответственность'],
    ['LO-4', 'Трудное взаимодействие, исправления и завершение']
  ].map(([id, label]) => `| ${id} | ${label} | ${assessment.coverage[id].join(', ')} |`).join('\n'));
fs.writeFileSync(path.join(dir, 'exercises.md'), exercises.join('\n\n') + '\n', 'utf8');
fs.writeFileSync(path.join(dir, 'answers.md'), answers.join('\n\n') + '\n', 'utf8');
