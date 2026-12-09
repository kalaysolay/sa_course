import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';

// Единственная доменная доработка по CONTENT-COMPLIANCE-DOMAIN; SQL-сценарии сохраняются.
const runDir = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => fs.readFile(path.join(runDir, relative), 'utf8');
const write = (relative, text) => fs.writeFile(path.join(runDir, relative), text, 'utf8');
const names = [
  ['client_name', 'employee_name'],
  ['ТОО «Арман»', 'Нурлан Садыков'],
  ['ТОО «Вектор»', 'Мария Ким'],
  ['ТОО «Маяк»', 'Илья Орлов'],
  ['ТОО «Север»', 'Елена Волкова']
];
const replaceAll = (text, replacements) => replacements.reduce((result, [before, after]) => result.split(before).join(after), text);
const original = await read('03-lecture/draft-v1.md');
let lecture = original;
const paragraphs = [
  ['В предыдущем уроке мы добавляли данные с помощью `INSERT`. Теперь представим продолжение работы в Compliance: проверка клиента уже зарегистрирована, но ответственный ещё не назначен.', 'В предыдущем уроке мы разбирали добавление данных с помощью `INSERT`. Теперь возьмём отдельный учебный пример внутреннего Compliance: сотрудник подал декларацию, её проверка уже зарегистрирована, но ответственный ещё не назначен.'],
  ['Будем работать с небольшой очередью проверок клиентов. Это самостоятельный учебный пример Compliance с условными компаниями и сотрудниками. Его статусы и правила нужны для разбора SQL и не задают правила реального проекта.', 'Будем работать с небольшой очередью проверок деклараций сотрудников. В учебном сценарии сотрудник подаёт декларацию во внутреннюю систему Compliance, а комплаенс-офицер рассматривает её и фиксирует результат. Имена, статусы и правила этого набора условные: они помогают разобрать SQL и не устанавливают правила реального проекта.'],
  ['каждая её строка описывает одну проверку. В колонке `check_id` хранится уникальный номер проверки, в `client_name` — название клиента.', 'каждая её строка описывает одну проверку декларации. В колонке `check_id` хранится уникальный номер проверки, в `employee_name` — имя сотрудника, подавшего декларацию.'],
  ['Обратите внимание на две проверки ТОО «Арман»: название клиента повторяется, а номера проверок различаются. Это понадобится, когда будем выбирать конкретную строку.', 'Обратите внимание на две проверки деклараций Нурлана Садыкова: один сотрудник может подать разные декларации, поэтому его имя повторяется, а номера проверок различаются. Это понадобится, когда будем выбирать конкретную строку.'],
  ['Номер проверки и название клиента тоже сохранятся.', 'Номер проверки и имя сотрудника тоже сохранятся.'],
  ['**Выбрали проверку по названию клиента.**', '**Выбрали проверку по имени сотрудника.**']
];
for (const [before, after] of paragraphs) {
  assert.ok(lecture.includes(before), `Найден исходный фрагмент: ${before.slice(0, 45)}`);
  lecture = lecture.replace(before, after);
}
lecture = replaceAll(lecture, names);
const sqlBlocks = text => [...text.matchAll(/```sql\n([\s\S]*?)```/g)].map(match => match[1]);
assert.deepEqual(sqlBlocks(lecture), sqlBlocks(original), 'Все семь SQL-блоков сохранены без изменений');
assert.equal(sqlBlocks(lecture).length, 7);
assert.ok(!/client_name|провер[а-я]* клиент|ТОО|компаниями|названию клиента/.test(lecture));
await write('03-lecture/draft-v2.md', lecture);

let lab = replaceAll(await read('03-lecture/assets/update-lab.sql'), names);
if (!lab.includes('-- Внутренний Compliance: проверки деклараций сотрудников; имена и данные условные.')) {
  lab = lab.replace('-- Учебный стенд урока 70. Диалект: PostgreSQL.', '-- Учебный стенд урока 70. Диалект: PostgreSQL.\n-- Внутренний Compliance: проверки деклараций сотрудников; имена и данные условные.');
}
await write('03-lecture/assets/update-lab.sql', lab);
console.log(JSON.stringify({ status: 'written', lecture: '03-lecture/draft-v2.md', dataset: '03-lecture/assets/update-lab.sql', sqlBlocksUnchanged: 7 }));

let assessmentText = replaceAll(await read('04-assessment/draft.json'), names);
assessmentText = replaceAll(assessmentText, [
  ['Название клиента', 'Имя сотрудника'],
  ['названия клиента', 'имени сотрудника'],
  ['название клиента', 'имя сотрудника']
]);
const assessment = JSON.parse(assessmentText);
if (!assessment.setup.instructions.startsWith('Все задания относятся к проверкам деклараций сотрудников')) {
  assessment.setup.instructions = 'Все задания относятся к проверкам деклараций сотрудников во внутренней системе Compliance. ' + assessment.setup.instructions;
}
assessment.items.find(item => item.id === 'Q9').prompt = assessment.items.find(item => item.id === 'Q9').prompt.replace('Закрой старые проверки', 'Закрой старые проверки деклараций');
await write('04-assessment/draft.json', JSON.stringify(assessment, null, 2) + '\n');

const renderer = replaceAll(await read('99-package/render-assessment.mjs'), [['client_name', 'employee_name']]);
await write('99-package/render-assessment.mjs', renderer);
const project = (await read('05-project/task.md')).replace('проверок клиентов', 'проверок деклараций сотрудников во внутренней системе Compliance');
await write('05-project/task.md', project);
