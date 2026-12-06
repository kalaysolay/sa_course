import fs from 'node:fs';
import assert from 'node:assert/strict';
import { validateBySchemaName } from '../../../src/validation.mjs';
import { deterministicAssessmentReview } from '../../../src/pipelinePolicy.mjs';
const root='D:/Projects/sa_course';
const dir=new URL('../',import.meta.url);
const read=p=>fs.readFileSync(new URL(p,dir),'utf8').replaceAll('\r\n','\n');
const write=(p,t)=>fs.writeFileSync(new URL(p,dir),t,'utf8');
const base=JSON.parse(read('00-input/previous-assessment.json'));
const assessment=structuredClone(base);
const additions=[
  {
    id:'Q8',
    title:'Разрешить replay, сохранив историю',
    type:'application',
    learningOutcomes:['LO-2','LO-4'],
    question:'Поставка screening-42-r1 попала в quarantine: корректный код страны KZ ошибочно отклонён из-за дефекта импортёра. Последний применённый выпуск — 41. Дефект исправили. Поставщик отвечает: «Файл правильный, просто уберите его из карантина». Опишите решение оператора: какие факты проверить, как связать новую попытку с прежним отказом, сохранять ли байты и batchId и когда можно сообщить APPLIED. Затем измените одно условие: до replay успешно загружен полный снимок состояния после выпуска 44. Как изменится решение?',
    answer:'Перемещение файла не применяет данные. Для replay нужно отдельно зафиксированное разрешение и основание — исправленный дефект импортёра. Оператор проверяет сохранённый результат поставки, отсутствие прежнего применения 42, неизменность исходных байтов и допустимость выпуска по порядку: после 41 ожидается 42. Для неизменных данных сохраняется screening-42-r1; создаётся новая попытка с номером, ссылкой на прежний отказ и указанием разрешившего. Старый отчёт не переписывается. Новая попытка заново проходит проверки и фиксирует изменения, последний выпуск и результат вместе. Только после успешной фиксации можно подтвердить APPLIED. Если уже применён полный снимок после 44, старую дельту 42 не накатывают: инцидент закрывают со ссылкой на восстановление снимком, текущий выпуск остаётся 44, следующий ожидаемый — 45.',
    explanation:'Quarantine изолирует поставку для разбора. Решение человека разрешает новую попытку, но не подменяет валидацию и бизнес-результат. Исправление импортёра позволяет обработать прежние байты; более новый восстановленный снимок меняет допустимость старой дельты.',
    criteria:[
      'Не предлагает считать перемещение файла или решение оператора успешным применением.',
      'До replay проверяет отсутствие уже выполненного применения, неизменность байтов и допустимость sequence.',
      'Сохраняет исходные байты и batchId, прежний отказ и отдельную историю новой разрешённой попытки.',
      'Связывает APPLIED с успешной проверкой и совместной фиксацией результата, данных и номера выпуска.',
      'При снимке после 44 запрещает применение 42, сохраняет выпуск 44 и называет следующим 45.'
    ]
  },
  {
    id:'Q9',
    title:'Безопасная диагностика устаревшего справочника',
    type:'application',
    learningOutcomes:['LO-2','LO-4'],
    question:'В 02:20 UTC монитор SFTP зелёный: CSV выпуска 42 получен. Но проверка поставки завершилась отказом, а справочник остался на выпуске 41. Ответственный поставщика не отвечает. Коллега предлагает отметить обмен успешным и приложить к общему инциденту полный CSV, пароль SFTP и закрытый ключ. Подготовьте безопасную карточку инцидента: какие наблюдения и идентификаторы включить, какие данные исключить, кто должен разбирать исходный файл и разрешать replay, какие показатели показать бизнесу и что делать до ответа поставщика?',
    answer:'В карточке разделяют доставку и применение: выпуск 42 получен, попытка отклонена по безопасно описанной причине, последним применённым остаётся 41. Указывают источник, batchId, sequence, номер попытки, время, этап, код причины, ссылку на защищённый отчёт и ответственного. В общий инцидент не прикладывают пароль, закрытый ключ или полный CSV с потенциально чувствительным содержимым; сообщение парсера также проверяют на утечку строки. Исходник в quarantine доступен уполномоченному разборщику, а право разрешать replay назначается отдельно и не следует автоматически из права читать журнал. На мониторинге показывают последний применённый выпуск и его возраст, результат и время проверки 42, возраст неразобранной поставки и назначенного владельца. Дежурный фиксирует обращение и эскалирует по согласованному маршруту. По учебному правилу с 02:20 новые проверки идут на ручной разбор до восстановления; зелёный канал и молчание поставщика не разрешают снять это ограничение.',
    explanation:'Успех передачи не доказывает свежесть справочника. Диагностические идентификаторы помогают связать события без публикации секретов, а разные права на журнал, исходники и replay ограничивают риск во время инцидента.',
    criteria:[
      'Одновременно отражает получение 42, отказ попытки и состояние данных на выпуске 41; не объявляет обмен успешно применённым.',
      'Включает источник, идентификатор поставки, номер выпуска и попытки, время, этап, безопасную причину и ответственного.',
      'Исключает пароль, закрытый ключ и полное чувствительное содержимое; отдельно учитывает утечку через текст ошибки.',
      'Разграничивает доступ к исходнику, журналам и разрешению replay.',
      'Предлагает показатели свежести и возраста разбора, эскалацию и сохранение ручного разбора новых проверок до восстановления.'
    ]
  }
];
assessment.items.push(...additions);
const brief=JSON.parse(read('01-brief/lesson-brief-final.json'));
assessment.selfCheck={...(assessment.selfCheck||{}),coverage:Object.fromEntries(brief.learningOutcomes.map(lo=>[lo.id,assessment.items.filter(i=>i.learningOutcomes.includes(lo.id)).map(i=>i.id)])),retainedOriginalItems:['Q1','Q2','Q3','Q4','Q5','Q6','Q7'],newSkillCoverage:{quarantineStatesAndControlledReplay:['Q8'],safeDiagnosticsAndFreshness:['Q9']}};
assert.deepEqual(assessment.items.slice(0,7),base.items);
assert.equal(assessment.items.length,9);
assert.deepEqual(assessment.items.filter(i=>i.type==='project_case').map(i=>i.id),['Q7']);
write('04-assessment/draft.json',JSON.stringify(assessment,null,2)+'\n');
let exercises=read('00-input/previous-package/exercises.md').trimEnd()+'\n';
for(const item of additions)exercises+=`\n## ${item.id}. ${item.title}\n\n${item.question}\n`;
write('04-assessment/exercises.md',exercises);
const oldAnswers=read('00-input/previous-package/answers.md');
let answers=oldAnswers.slice(0,oldAnswers.indexOf('## Покрытие целей урока')).trimEnd()+'\n';
for(const item of additions)answers+=`\n## ${item.id}. ${item.title}\n\n${item.answer}\n\n${item.explanation}\n\n**Что проверяем**\n\n${item.criteria.map(c=>'- '+c).join('\n')}\n`;
answers+='\n## Покрытие целей урока\n\n';
for(const lo of brief.learningOutcomes)answers+=`- ${lo.text} Задания ${assessment.selfCheck.coverage[lo.id].join(', ')}.\n`;
write('04-assessment/answers.md',answers);
validateBySchemaName(root,'assessment.schema.json',assessment);
const review=deterministicAssessmentReview(brief,assessment);
assert.equal(review.verdict,'APPROVED');
write('04-assessment/review.json',JSON.stringify(review,null,2)+'\n');
console.log(JSON.stringify({status:review.verdict,items:assessment.items.length,originalSevenUnchanged:true,projectCase:'Q7',coverage:assessment.selfCheck.coverage}));
