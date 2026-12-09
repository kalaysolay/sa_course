import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { PGlite } from 'file:///C:/Users/homepc/.codex/tmp/lesson-66-sql-check/package/dist/index.js';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const run = path.dirname(here);
const root = path.resolve(run, '../..');
const brief = JSON.parse(await fs.readFile(path.join(run, '01-brief/lesson-brief-final.json'), 'utf8'));
const main = `SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
HAVING COUNT(*) >= 2
ORDER BY employee_id;`;
const groups = main.replace('HAVING COUNT(*) >= 2\n', '');
const badWhere = `SELECT employee_id, COUNT(*) AS review_count
FROM compliance_requests
WHERE status = 'needs_review' AND COUNT(*) >= 2
GROUP BY employee_id;`;
const badAlias = main.replace('HAVING COUNT(*) >= 2', 'HAVING review_count >= 2');
const scoreRows = groups.replace("status = 'needs_review'", "status = 'needs_review' AND risk_score >= 80");
const zero = main.replace('>= 2', '= 0');
const countValues = `SELECT employee_id, COUNT(*) AS review_count,
       COUNT(risk_score) AS scored_count, AVG(risk_score) AS average_known_score
FROM compliance_requests
WHERE status = 'needs_review'
GROUP BY employee_id
ORDER BY employee_id;`;
const report = countValues.replace('ORDER BY employee_id;', 'HAVING COUNT(*) >= 2 AND AVG(risk_score) >= 70\nORDER BY employee_id;');
const items = [
  {id:'A1', type:'short_answer', title:'Уровень условия', learningOutcomes:['LO1'],
    prompt:'В отчёте нужны сотрудники, у которых не менее двух обращений ожидают проверки. Где проверять состояние needs_review, а где — количество обращений? Объясните, что проверяется для одной строки и что — для группы.',
    answer:'Состояние обращения проверяем в WHERE status = \'needs_review\'. Количество проверяем в HAVING COUNT(*) >= 2 после группировки по employee_id. WHERE определяет, какие обращения считаем; HAVING определяет, какие полученные группы показываем.',
    explanation:'Если сначала считать все обращения сотрудника, закрытые тоже изменят показатель. Оба условия нужны и решают разные части требования.',
    criteria:['Условие по состоянию отнесено к WHERE.','Условие по количеству отнесено к HAVING.','Названа группа — сотрудник — и объяснена последовательность.']},
  {id:'A2', type:'result_prediction', title:'Строки и группы', learningOutcomes:['LO1','LO3'],
    prompt:'Не выполняя запрос ниже, выпишите номера обращений после WHERE, группы с количеством до HAVING и конечные строки. Почему сотрудники 104 и 102 исчезают на разных этапах?', promptSql:main,
    answer:'После WHERE: request_id 1, 2, 4, 6, 7, 8. До HAVING: (101, 2), (102, 1), (103, 3). Итог: (101, 2), (103, 3). У 104 не осталось строк после WHERE; у 102 возникла группа, но количество 1 не прошло порог 2.',
    explanation:'Отсутствующая группа и существующая группа, исключённая по показателю, — разные причины отсутствия сотрудника в отчёте.',
    criteria:['Все шесть request_id указаны без закрытых обращений.','Названы все три промежуточные группы.','Правильно объяснены причины отсутствия 102 и 104.'], checks:[{sql:main,expected:[[101,2],[103,3]]}]},
  {id:'A3', type:'sql', title:'Ровно на границе', learningOutcomes:['LO2','LO3'],
    prompt:'Напишите три запроса с подсчётом обращений needs_review по сотруднику: «не менее двух», «больше двух», «не менее четырёх». Верните employee_id и review_count, отсортируйте по employee_id. Предскажите результаты и назовите строку, проверяющую знак равенства.',
    answer:'Для «не менее двух» используем >= 2: (101, 2), (103, 3). Для «больше двух» — > 2: (103, 3). Для «не менее четырёх» — >= 4: пустой результат. Сотрудник 101 с двумя обращениями проверяет включение границы.',
    answerSql:[main,main.replace('>= 2','> 2'),main.replace('>= 2','>= 4')],
    explanation:'Пустой результат третьего запроса корректен: после отбора по состоянию ни у одного сотрудника нет четырёх обращений.',
    criteria:['Состав исходных строк одинаков во всех запросах.','Верно выбраны три оператора сравнения.','Итоги совпали, пустой результат объяснён.'], checks:[{sql:main,expected:[[101,2],[103,3]]},{sql:main.replace('>= 2','> 2'),expected:[[103,3]]},{sql:main.replace('>= 2','>= 4'),expected:[]}]},
  {id:'A4', type:'debug_sql', title:'Агрегат в WHERE', learningOutcomes:['LO1','LO4'],
    prompt:'Запрос намеренно содержит ошибку PostgreSQL. Исправьте его для требования «не менее двух обращений needs_review» и объясните причину ошибки. Назовите ожидаемые строки.', promptSql:badWhere,
    answer:'Убираем COUNT(*) >= 2 из WHERE и добавляем HAVING COUNT(*) >= 2 после GROUP BY. Итог: (101, 2), (103, 3). WHERE отбирает исходные строки; агрегат группы этого же уровня запроса ещё не является доступным условием такого отбора.', answerSql:[main],
    explanation:'Исправление должно сохранить WHERE по состоянию. Удаление всего WHERE включило бы закрытые обращения и изменило задачу.',
    criteria:['Агрегат удалён из WHERE.','Состояние осталось в WHERE; порог стоит в HAVING.','Дана причина ошибки и правильный результат.'], checks:[{sql:badWhere,error:'42803'},{sql:main,expected:[[101,2],[103,3]]}]},
  {id:'A5', type:'debug_sql', title:'Выходной алиас', learningOutcomes:['LO4'],
    prompt:'Почему PostgreSQL отклоняет этот запрос на нашей таблице? Исправьте только проблемное условие, сохранив понятное имя столбца результата. Правило ответа относится к PostgreSQL.', promptSql:badAlias,
    answer:'review_count — выходной алиас SELECT, а не исходный столбец. В PostgreSQL он недоступен в HAVING. Заменяем условие на HAVING COUNT(*) >= 2; AS review_count сохраняем. Итог: (101, 2), (103, 3).', answerSql:[main],
    explanation:'Разрешение выходных алиасов в ORDER BY PostgreSQL не означает такого же разрешения в HAVING. Не переносим эту особенность автоматически на другие диалекты.',
    criteria:['Верно объяснено происхождение review_count.','В HAVING повторён COUNT(*), имя результата сохранено.','Нет обобщения на все СУБД.'],checks:[{sql:badAlias,error:'42703'},{sql:main,expected:[[101,2],[103,3]]}]},
  {id:'A6', type:'sql_analysis', title:'Запрос работает, смысл изменился', learningOutcomes:['LO1','LO3','LO4'],
    prompt:'Разработчик предложил этот запрос вместо отчёта о сотрудниках минимум с двумя обращениями needs_review. Он выполняется. Соответствует ли требованию? Рассчитайте результат. Что получится, если к нему добавить HAVING COUNT(*) >= 2?', promptSql:scoreRows,
    answer:'Требованию не соответствует. Условие risk_score >= 80 оставляет только обращения 1, 4 и 6. Результат: (101, 1), (102, 1), (103, 1). С добавлением HAVING COUNT(*) >= 2 результат пустой. Для исходного требования убираем условие по баллу и используем обычный запрос с HAVING.', answerSql:[main],
    explanation:'Подмена отбора групп отбором исходных обращений меняет сам показатель. Корректный синтаксис не гарантирует соответствия бизнес-вопросу.',
    criteria:['Названы три выбранных обращения и три количества 1.','Указан пустой результат после добавления HAVING.','Исправление возвращает исходное требование без фильтра по баллу.'],checks:[{sql:scoreRows,expected:[[101,1],[102,1],[103,1]]},{sql:scoreRows.replace('ORDER BY employee_id;','HAVING COUNT(*) >= 2\nORDER BY employee_id;'),expected:[]}]},
  {id:'A7', type:'debug_sql', title:'Обращения и заполненные баллы', learningOutcomes:['LO3','LO4'],
    prompt:'Для сотрудника 103 среди обращений needs_review известны баллы 90 и 50, ещё один балл — NULL. Чему равны COUNT(*), COUNT(risk_score) и AVG(risk_score)? Коллега ищет сотрудников минимум с тремя обращениями через HAVING COUNT(risk_score) >= 3. Объясните ошибку, исправьте условие и назовите результат.',
    answer:'Для 103: COUNT(*) = 3, COUNT(risk_score) = 2, AVG(risk_score) = (90 + 50) / 2 = 70. Неверное условие не вернёт никого. Для количества обращений нужно HAVING COUNT(*) >= 3: результат (103, 3). NULL не является нулевым баллом и не входит в знаменатель AVG.',answerSql:[main.replace('>= 2','>= 3')],
    explanation:'COUNT(столбец) измеряет заполненность столбца. При одной строке на обращение COUNT(*) измеряет обращения независимо от заполненности балла.',
    criteria:['Правильно названы 3, 2 и 70 с делением на два.','Объяснена разница показателей.','Исправленный запрос возвращает 103 с количеством 3.'],checks:[{sql:countValues,expected:[[101,2,2,70],[102,1,1,90],[103,3,2,70]]},{sql:main.replace('>= 2','>= 3').replace('HAVING COUNT(*)','HAVING COUNT(risk_score)'),expected:[]},{sql:main.replace('>= 2','>= 3'),expected:[[103,3]]}]},
  {id:'A8', type:'result_prediction', title:'Группа с нулём', learningOutcomes:['LO3'],
    prompt:'Коллега хочет найти сотрудников без обращений на проверке и выполняет запрос ниже. Появится ли сотрудник 104 с нулём? Объясните результат без написания нового запроса с JOIN. Сколько строк останется в исходной таблице после этого SELECT?',promptSql:zero,
    answer:'Результат пустой. После WHERE группы есть только у 101, 102 и 103; в каждой хотя бы одна строка. Группы 104 нет, поэтому HAVING COUNT(*) = 0 её не восстановит. В исходной таблице по-прежнему 9 строк: SELECT с HAVING их не удаляет.',
    explanation:'Обычная группировка оставшихся строк не создаёт записи о сотрудниках, для которых ни одна строка не прошла WHERE. Поиск отсутствующих связанных записей требует отдельного приёма, который здесь не требуется.',
    criteria:['Предсказан пустой результат без строки (104, 0).','Объяснено отсутствие группы после WHERE.','Указаны 9 неизменённых исходных строк.'],checks:[{sql:zero,expected:[]},{sql:'SELECT COUNT(*) AS source_count FROM compliance_requests;',expected:[[9]]}]},
  {id:'A9', type:'project_case', title:'Условие отчёта Compliance', learningOutcomes:['LO1','LO2','LO3','LO4'],
    prompt:'Комплаенс-офицер просит учебный отчёт: учитывать только обращения needs_review; одна строка отчёта — сотрудник. Показывать сотрудников минимум с двумя такими обращениями и средним известным баллом не ниже 70. Вернуть employee_id, количество всех выбранных обращений review_count, количество заполненных баллов scored_count и средний известный балл average_known_score; сортировка по employee_id. Напишите SQL, ожидаемые строки и краткое пояснение, почему NULL не уменьшает review_count. Порог задан только для упражнения, выводов о нарушениях не делаем.',
    answer:'Получаем (101, 2, 2, 70) и (103, 3, 2, 70). WHERE выбирает нужные состояния; GROUP BY задаёт строку отчёта; HAVING одновременно проверяет количество и средний балл. COUNT(*) учитывает и обращение 103 с неизвестным баллом; AVG учитывает только два известных значения. Граница 70 включается.',answerSql:[report],
    explanation:'Это проверяемое описание отчёта: определены исходные строки, единица результата, показатели и границы. Канонический проектный артефакт не требуется; сохраняем учебный SQL в материалах урока.',
    criteria:['Есть WHERE по needs_review и GROUP BY employee_id.','Оба порога стоят в HAVING с >=, без выходных алиасов.','Все четыре столбца и две ожидаемые строки верны.','NULL учитывается в количестве обращений и исключается из среднего.'],checks:[{sql:report,expected:[[101,2,2,70],[103,3,2,70]]}]}
];

const assessment = {topicId:'SQL-HAVING', dataset:'assets/having-data.sql', estimatedMinutes:40, items, coverage:Object.fromEntries(brief.learningOutcomes.map(lo=>[lo.id,items.filter(i=>i.learningOutcomes.includes(lo.id)).map(i=>i.id)]))};
const intro = `Все задания используют одну учебную таблицу \`compliance_requests\`. Одна строка — одно обращение сотрудника во внутреннюю Compliance-систему. \`request_id\` — уникальный номер обращения; \`employee_id\` — номер сотрудника; \`status\` — состояние; \`risk_score\` — условный учебный балл или \`NULL\`, если он неизвестен. \`needs_review\` означает «ожидает ручной проверки», \`closed\` — «закрыто».\n\n[SQL-набор с данными](assets/having-data.sql) создаёт временную таблицу. Выполните его один раз в отдельном учебном подключении PostgreSQL и решайте задания в том же подключении. Все задания независимы: исходные данные не меняем. Для расчёта вручную данные приведены ниже.\n\n| request_id | employee_id | status | risk_score |\n|---:|---:|---|---:|\n| 1 | 101 | needs_review | 80 |\n| 2 | 101 | needs_review | 60 |\n| 3 | 101 | closed | 30 |\n| 4 | 102 | needs_review | 90 |\n| 5 | 102 | closed | 20 |\n| 6 | 103 | needs_review | 90 |\n| 7 | 103 | needs_review | NULL |\n| 8 | 103 | needs_review | 50 |\n| 9 | 104 | closed | 10 |\n\nСначала предскажите результат, затем проверьте запросом и объясните расхождение, если оно появилось. Задания 4 и 5 содержат намеренные ошибки; исправьте их перед запуском.\n`;
const fence = sql => '\n```sql\n'+sql+'\n```\n';
const exercises = '# Практика 66. HAVING\n\n'+intro+items.map((i,n)=>`\n## ${n+1}. ${i.title}\n\n${i.prompt}\n${i.promptSql?fence(i.promptSql):''}\nКритерии проверки:\n\n${i.criteria.map(c=>'- '+c).join('\n')}\n`).join('')+'\nСверьте решение с [ответами и объяснениями](answers.md).\n';
const coverageTable = '| Результат обучения | Задания |\n|---|---|\n'+brief.learningOutcomes.map(lo=>`| ${lo.id}: ${lo.description} | ${assessment.coverage[lo.id].map(id=>id.slice(1)).join(', ')} |`).join('\n');
const answers = '# Ответы 66. HAVING\n\nВсе результаты относятся к девяти исходным строкам из [практики](exercises.md). SQL ниже рассчитан на PostgreSQL.\n'+items.map((i,n)=>`\n## ${n+1}. ${i.title}\n\n${i.answer}\n${(i.answerSql||[]).map(fence).join('')}\n${i.explanation}\n`).join('')+'\n## Покрытие результатов обучения\n\n'+coverageTable+'\n';
await fs.mkdir(here,{recursive:true});
await fs.writeFile(path.join(here,'draft.json'),JSON.stringify(assessment,null,2)+'\n');
await fs.writeFile(path.join(here,'exercises.md'),exercises);
await fs.writeFile(path.join(here,'answers.md'),answers);
validateBySchemaName(root,'assessment.schema.json',assessment);
assert.equal(items.length,9);
assert.equal(new Set(items.map(i=>i.id)).size,items.length);
const review=deterministicAssessmentReview(brief,assessment);
assert.equal(review.verdict,'APPROVED');
const db = new PGlite();
const version = (await db.query('SELECT version() AS version')).rows[0].version;
await db.exec(await fs.readFile(path.join(run,'03-lecture/assets/having-data.sql'),'utf8'));
const sqlChecks=[];
for(const item of items) for(const [index,check] of (item.checks||[]).entries()) {
  if(check.error){let code;try{await db.query(check.sql);}catch(e){code=e.code;}assert.equal(code,check.error,`${item.id} expected SQL error`);sqlChecks.push({item:item.id,index,expectedError:check.error,actualError:code,status:'PASSED'});}
  else {const result=await db.query(check.sql);const actual=result.rows.map(row=>Object.values(row).map(v=>typeof v==='string'&&/^\d+(\.\d+)?$/.test(v)?Number(v):v));assert.deepEqual(actual,check.expected,`${item.id} expected rows`);sqlChecks.push({item:item.id,index,actual,status:'PASSED'});}
}
await db.close();
const links=[...exercises.matchAll(/\[[^\]]+\]\(([^)]+)\)/g),...answers.matchAll(/\[[^\]]+\]\(([^)]+)\)/g)].map(m=>m[1]);
for(const link of links){const dest=link.startsWith('assets/')?path.join(run,'03-lecture',link):path.join(here,link);await fs.access(dest);}
await fs.writeFile(path.join(here,'self-check.json'),JSON.stringify({status:'PASSED',schema:'PASSED',itemCount:items.length,coverageReview:review,links:'PASSED: package-relative links resolve after assembly',sqlEngine:version,sqlChecks},null,2)+'\n');
console.log(JSON.stringify({status:'PASSED',items:items.length,coverage:assessment.coverage,sqlChecks:sqlChecks.length,files:['draft.json','exercises.md','answers.md','self-check.json']}));
