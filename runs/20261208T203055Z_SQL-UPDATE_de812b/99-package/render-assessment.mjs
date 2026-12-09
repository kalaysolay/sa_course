import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// Оба студенческих документа формируются из одних формулировок, ответов и критериев.
const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const assessmentDir = path.join(runDir, '04-assessment');
const assessment = JSON.parse(await fs.readFile(path.join(assessmentDir, 'draft.json'), 'utf8'));
const setup = `## Как выполнять\n\n${assessment.setup.instructions}\n\nСкачайте [SQL-стенд](${assessment.setup.asset}). Все значения условные. Статусы: \`new\` — зарегистрирована, \`in_review\` — рассматривается, \`closed\` — завершена. \`NULL\` означает отсутствие значения.\n\n`;
const cols = ['check_id', 'employee_name', 'status', 'assigned_to', 'attempts', 'review_note'];
const table = `| ${cols.join(' | ')} |\n| ${cols.map(() => '---').join(' | ')} |\n${assessment.setup.initialState.map(row => `| ${cols.map(col => row[col] === null ? 'NULL' : row[col]).join(' | ')} |`).join('\n')}\n\n`;
const submissions = {
  Q1: 'Выбор команды с объяснением, три части будущего запроса и смысл знака равенства.',
  Q2: 'SQL и прогноз состояния изменённой проверки с указанием сохранённых полей и остальных строк.',
  Q3: 'Результаты первого и второго запусков, объяснение отбора и разделителя присваиваний.',
  Q4: 'SELECT, UPDATE, ожидаемые номера и значения до и после изменения.',
  Q5: 'Прогноз каждого из четырёх запусков и способ проверки без повторения изменения.',
  Q6: 'Прогноз ошибочного опыта до и после отката, исправленный SQL и объяснение выбора по номеру.',
  Q7: 'Две исправленные ошибки, SELECT и UPDATE, ожидаемые номера и сохранённые поля.',
  Q8: 'Интерпретация сообщения, проверочный SELECT и следующий шаг по уточнению задачи.',
  Q9: 'Уточнения и действие при отсутствии ответа; полный учебный SQL-цикл, три состояния проверки и ограничения проверки/отката.'
};
const exercises = '# Практика 70. UPDATE\n\nСначала решите задания самостоятельно, затем сверьтесь с ответами. В заданиях на прогноз можно рассуждать без выполнения SQL; опасный опыт без WHERE показан только внутри откатываемого учебного блока.\n\n' + setup + '## Исходный набор\n\n' + table + assessment.items.map((item, index) => `## ${index + 1}. ${item.title}\n\n${item.prompt}\n\n**Что сдать:** ${submissions[item.id]}\n\n`).join('') + '## Самопроверка\n\nПеред сверкой отметьте: для каждого запроса указан охват по номерам, новые значения отделены от сохранённых, объяснены повторный запуск и нулевой результат, а учебный откат завершён до фиксации. Решения и критерии — в [ответах](answers.md).\n';
const answers = '# Ответы 70. UPDATE\n\nСравнивайте не только SQL, но и выбранные номера, значения полей и объяснение. Эквивалентная запись условия допустима, если она выбирает ровно нужные строки. RETURNING — возможность PostgreSQL; порядок его строк не является критерием.\n\n' + setup + assessment.items.map((item, index) => `## ${index + 1}. ${item.title}\n\n${item.answer.explanation}\n\n${item.answer.sql ? '```sql\n' + item.answer.sql + '\n```\n\n' : ''}**Ожидаемый результат:** ${item.answer.expectedResult}\n\n**Критерии самопроверки:**\n\n${item.answer.criteria.map(criterion => '- ' + criterion).join('\n')}\n\n`).join('') + '## Покрытие целей урока\n\n| Цель | Что проверяем | Задания |\n| --- | --- | --- |\n| LO1 | UPDATE и INSERT; роли частей команды | 1, 3, 8, 9 |\n| LO2 | Одна строка, несколько полей и сохранённые значения | 2, 3, 6, 9 |\n| LO3 | Группа, вычисление, повтор и охват WHERE | 4, 5, 6, 7 |\n| LO4 | Проверка результата, UPDATE 0 и учебный откат | 3, 4, 5, 6, 8, 9 |\n\nПрактика создаёт учебные SQL-примеры и решения внутри пакета урока. Отдельный канонический документ проекта в этом уроке не требуется.\n';
await fs.writeFile(path.join(assessmentDir, 'exercises.md'), exercises, 'utf8');
await fs.writeFile(path.join(assessmentDir, 'answers.md'), answers, 'utf8');
console.log(JSON.stringify({ status: 'written', items: assessment.items.length, documents: ['exercises.md', 'answers.md'] }));
