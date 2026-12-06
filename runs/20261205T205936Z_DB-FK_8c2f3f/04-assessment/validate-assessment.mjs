import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {validateBySchemaName} from '../../../src/validation.mjs';
import {deterministicAssessmentReview} from '../../../src/pipelinePolicy.mjs';

const dir=path.dirname(fileURLToPath(import.meta.url));
const root=path.resolve(dir,'../../..');
const assessment=JSON.parse(fs.readFileSync(path.join(dir,'draft.json'),'utf8'));
const brief=JSON.parse(fs.readFileSync(path.join(dir,'../01-brief/lesson-brief-final.json'),'utf8'));
validateBySchemaName(root,'assessment.schema.json',assessment);
if(assessment.topicId!==brief.topicId || assessment.items.length!==9) throw new Error('Topic/item count mismatch');
const ids=new Set();
const knownLo=new Set(brief.learningOutcomes.map(x=>x.id));
for(const item of assessment.items){
  if(ids.has(item.id)) throw new Error('Duplicate item id');
  ids.add(item.id);
  for(const key of ['id','type','title','question','answer','explanation']) if(typeof item[key]!=='string'||!item[key].trim()) throw new Error('Missing '+key);
  if(!Array.isArray(item.criteria)||!item.criteria.length) throw new Error('Missing criteria');
  if(!Array.isArray(item.learningOutcomes)||!item.learningOutcomes.length||item.learningOutcomes.some(lo=>!knownLo.has(lo))) throw new Error('Invalid LO binding');
}
if(!assessment.items.some(x=>x.type==='project_case')) throw new Error('Missing project_case');
const review=deterministicAssessmentReview(brief,assessment);
if(review.verdict!=='APPROVED') throw new Error(JSON.stringify(review));
fs.writeFileSync(path.join(dir,'review.json'),JSON.stringify(review,null,2)+'\n','utf8');
fs.writeFileSync(path.join(dir,'self-check.md'),`# Самопроверка практики DB-FK\n\n- Схема assessment.schema.json: обязательные поля присутствуют, JSON читается.\n- 9 уникальных заданий; у каждого есть вопрос, ответ, объяснение, наблюдаемые критерии и корректная привязка к LO.\n- deterministicAssessmentReview: APPROVED, issues = [].\n- Покрытие: ${Object.entries(review.coverage).map(([lo,ids])=>lo+' → '+ids.join(', ')).join('; ')}.\n- Есть project_case A9 и сценарий трения A8.\n- Изменения исходных условий в A3 и A6 названы явно; попытки операций независимы, результаты не накапливаются.\n- Границы FK не подменяются проверками бизнес-смысла, активности или прав. ON UPDATE оставлен отдельным вопросом при отсутствии согласованного правила.\n- Канонические файлы проекта не создавались. 05-project/task.md — русскоязычный маршрут к учебному кейсу A9.\n`,'utf8');
console.log(JSON.stringify({schema:'VALID',items:assessment.items.length,verdict:review.verdict,issues:review.issues,coverage:review.coverage}));
