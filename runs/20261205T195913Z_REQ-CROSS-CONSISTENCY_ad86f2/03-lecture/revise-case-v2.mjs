import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLectureHeading, validateLecturePackageFormat } from '../../../src/validation.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const run = path.resolve(here, '..');
const root = path.resolve(run, '../..');
const brief = JSON.parse(fs.readFileSync(path.join(run,'01-brief/lesson-brief-final.json'),'utf8'));
const passport = JSON.parse(fs.readFileSync(path.join(run,'00-input/topic-passport.json'),'utf8'));
let lecture = fs.readFileSync(path.join(here,'draft-v1.md'),'utf8');
const replaceOne = (oldText, newText) => {
  if (!lecture.includes(oldText)) throw new Error(`Expected text missing: ${oldText}`);
  lecture = lecture.replace(oldText,newText);
};
replaceOne('Представьте ревью функции завершения проверки в Compliance.', 'Представьте ревью функции завершения внутренней проверки обращения сотрудника в Compliance.');
replaceOne('В нашем примере объект — проверка клиента.', 'В нашем примере объект — внутренняя проверка обращения сотрудника комплаенс-офицером. Проверка и обращение — разные сущности: обращение содержит вопрос сотрудника, а проверка описывает работу офицера по этому обращению. Идентификатор проверки обозначим `checkId`, идентификатор обращения — `requestId`. Далее говорим о состоянии именно проверки.');
const roles = [
  ['Проверяющий','Комплаенс-офицер'],
  ['проверяющего','комплаенс-офицера'],
  ['проверяющему','комплаенс-офицеру'],
  ['проверяющим','комплаенс-офицером'],
  ['проверяющий','комплаенс-офицер']
];
for (const [oldText,newText] of roles) lecture=lecture.replaceAll(oldText,newText);
replaceOne('"id": 42,','"checkId": 42,');
replaceOne('В ней `id` обозначает идентификатор, `status` хранит этап работы, `decision_code` — решение.', 'В ней `id` обозначает идентификатор проверки и соответствует `checkId` в API, `request_id` ссылается на обращение и соответствует `requestId`, `status` хранит этап работы, `decision_code` — решение офицера.');
replaceOne('| Идентификатор | В API и связях данных указан ID проверки или ID клиента? |', '| Идентификатор | В API и связях данных указан `checkId` проверки или `requestId` обращения сотрудника? |');
replaceOne('Число 42 может быть идентификатором клиента и одновременно встречаться как идентификатор проверки.', 'Число 42 может быть значением `requestId` обращения сотрудника и одновременно встречаться как `checkId` другой сущности — проверки.');
const forbidden = [...lecture.matchAll(/клиент\p{L}*|clientId|KYC|проверяющ\p{L}*/giu)].map(m=>m[0]);
if(forbidden.length) throw new Error(`Old case references remain: ${forbidden.join(', ')}`);
const beforeHeadings = fs.readFileSync(path.join(here,'draft-v1.md'),'utf8').split('\n').filter(l=>/^#{1,6} /.test(l));
const afterHeadings = lecture.split('\n').filter(l=>/^#{1,6} /.test(l));
if(JSON.stringify(beforeHeadings)!==JSON.stringify(afterHeadings)) throw new Error('Headings changed');
validateBySchemaName(root,'lesson-brief.schema.json',brief);
validateLectureHeading(lecture,passport);
// Полный локальный эквивалент assertDeterministicQuality из оркестратора.
if(!lecture.trim()) throw new Error('QUALITY_GATE_EMPTY_LECTURE');
if(lecture.length<1000) throw new Error('QUALITY_GATE_LECTURE_TOO_SHORT');
for(const item of brief.mustCover||[]) {
  if(!lecture.toLowerCase().includes(item.toLowerCase())) throw new Error(`QUALITY_GATE_MUST_COVER_MISSING: ${item}`);
}
if(!lecture.includes('Compliance')) throw new Error('QUALITY_GATE_PROJECT_CASE_MISSING');
const issues=validateLecturePackageFormat(lecture,passport);
const links=[...lecture.matchAll(/\[[^\]]+\]\(([^)]+)\)/g)].map(m=>m[1]);
const broken=links.filter(link=>!/^https?:\/\//.test(link)&&!link.startsWith('#')&&!fs.existsSync(path.resolve(here,link)));
if(broken.length)issues.push({id:'FMT-LOCAL-LINK',severity:'major',links:broken});
fs.writeFileSync(path.join(here,'draft-v2.md'),lecture,'utf8');
const report={artifact:'03-lecture/draft-v2.md',verdict:issues.length?'REJECTED':'APPROVED',checks:{briefRequiredFields:true,lectureHeading:true,markdownPackageFormat:issues.length===0,localLinkIntegrity:broken.length===0,headingsPreserved:true,noExternalClientCase:forbidden.length===0,assertDeterministicQuality:true,mustCoverVerbatimCount:(brief.mustCover||[]).length},characters:lecture.length,mermaidBlocks:(lecture.match(/^```mermaid/gm)||[]).length,publicLinks:links.filter(link=>/^https?:\/\//.test(link)),issues,note:'Точечная тематическая доработка; final.md не изменён. Требуется повторное semantic review.'};
fs.writeFileSync(path.join(here,'pre-review-checks-v2.json'),JSON.stringify(report,null,2)+'\n','utf8');
console.log(JSON.stringify(report,null,2));
if(issues.length)process.exitCode=1;
