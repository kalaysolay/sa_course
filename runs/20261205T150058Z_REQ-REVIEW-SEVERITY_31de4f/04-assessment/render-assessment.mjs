import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = path.dirname(fileURLToPath(import.meta.url));
const data = JSON.parse(fs.readFileSync(path.join(dir, 'draft.json'), 'utf8'));
const kind = {knowledge: 'Понимание', application: 'Применение', project_case: 'Проектный кейс'};
const exerciseParts = [`# ${data.title}`, data.instructions, 'Сначала выполните задания самостоятельно. В файле answers.md даны разборы и критерии. Полный проектный кейс — задание P08.'];
const answerParts = ['# Ответы и критерии к уроку 91', 'Это ориентиры для самопроверки. Назвать уровень без причинного обоснования недостаточно. Альтернативный уровень требует явного изменения условий; скрытое ограничение нельзя придумать вместо проверки факта.'];

for (const item of data.items) {
  exerciseParts.push(`## ${item.id}. ${kind[item.type]}`, `Проверяемые результаты: ${item.learningOutcomes.join(', ')}.`, item.question || item.task);
  answerParts.push(`## ${item.id}. Разбор`, item.answer || item.expectedResult, `**Почему:** ${item.explanation}`, '**Наблюдаемые критерии:**', item.criteria.map(value => `- ${value}`).join('\n'));
}

answerParts.push('## Карта покрытия результатов обучения', '| Результат | Что проверяется | Задания |\n| --- | --- | --- |\n| LO1 | Различение типа, severity, priority и статуса | K01, K02, A05, A07, P08 |\n| LO2 | Обоснование уровня сценарием и последствиями | K02, A03, A04, A05, A06, P08 |\n| LO3 | Проверяемая карточка и работа с недостающими фактами | A06, P08 |\n| LO4 | Разногласия, полномочия и повторная проверка | A04, A06, A07, P08 |', 'Авторский self-check: 8 заданий (2 на понимание, 5 на применение, 1 проектный кейс), все четыре результата покрыты. Это проверка покрытия автором, а не отдельное семантическое ревью.');
fs.writeFileSync(path.join(dir, 'exercises.md'), exerciseParts.join('\n\n') + '\n', 'utf8');
fs.writeFileSync(path.join(dir, 'answers.md'), answerParts.join('\n\n') + '\n', 'utf8');
