import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import {Orchestrator} from '../../src/orchestrator.mjs';
import {resolveTopic,loadCurriculum} from '../../src/curriculum.mjs';
import {validateLecturePackageFormat,validateBySchemaName} from '../../src/validation.mjs';
import {deterministicAssessmentReview} from '../../src/pipelinePolicy.mjs';
const root='D:/Projects/sa_course';
const jobs=[['INT-FILES','20261201T202837Z_INT-FILES_48f4c6'],['INT-SOAP','20261201T202838Z_INT-SOAP_f60769']];
const read=p=>fs.readFileSync(p,'utf8');
const json=p=>JSON.parse(read(p));
const sha=p=>crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex');
const files=d=>fs.readdirSync(d,{withFileTypes:true}).flatMap(e=>e.isDirectory()?files(path.join(d,e.name)):[path.join(d,e.name)]);
const published=process.argv.includes('--published');
const onlyTopic=process.argv.find(arg=>arg.startsWith('--topic='))?.slice(8);
const results=[];
for(const [id,runId]of jobs.filter(([id])=>!onlyTopic||id===onlyTopic)){
 const dir=path.join(root,'runs',runId),base=path.join(dir,'00-input/previous-package');
 const target=published?path.join(root,'output/M06',id):path.join(dir,'03-lecture');
 const lecturePath=path.join(target,published?'lecture.md':fs.existsSync(path.join(target,'final.md'))?'final.md':'draft-v1.md');
 const lecture=read(lecturePath),brief=json(path.join(dir,'01-brief/lesson-brief-final.json'));
 const topic=resolveTopic(loadCurriculum(root),id).topic;
 validateBySchemaName(root,'lesson-brief.schema.json',brief);
 assert.deepEqual(validateLecturePackageFormat(lecture,topic),[]);
 new Orchestrator(root).assertDeterministicQuality(topic,brief,lecture);
 assert.ok(!lecture.includes('\uFFFD'));
 const baseline=read(path.join(base,'lecture.md'));
 const code=(t,lang)=>[...t.matchAll(new RegExp('```'+lang+'\\r?\\n([\\s\\S]*?)```','g'))].map(m=>m[1].replaceAll('\r\n','\n'));
 if(id==='INT-SOAP'){
  for(const xml of code(baseline,'xml'))assert.ok(code(lecture,'xml').includes(xml),'Existing SOAP/XSD/WSDL example changed');
  for(const http of code(baseline,'http'))assert.ok(code(lecture,'http').includes(http),'Existing HTTP example changed');
 }else{
  for(const f of ['screening_delta_000042.csv','screening_delta_000042.ready.json'])assert.equal(sha(path.join(base,'assets',f)),sha(path.join(target,'assets',f)));
  const ready=json(path.join(target,'assets/screening_delta_000042.ready.json'));
  assert.equal(ready.sha256,sha(path.join(target,'assets',ready.fileName)));
 }
 let linkCount=0;
 for(const f of files(target).filter(f=>f.endsWith('.md'))){
  if(!published&&!f.endsWith(path.basename(lecturePath))&&!f.includes(path.sep+'assets'+path.sep))continue;
  for(const match of read(f).matchAll(/\[[^\]]*\]\(([^)]+)\)/g)){
   const href=match[1];if(/^(https?:|mailto:|#)/.test(href))continue;
   assert.ok(fs.existsSync(path.resolve(path.dirname(f),href.split('#')[0])),`${f}: broken link ${href}`);linkCount++;
  }
 }
 const result={topicId:id,runId,stage:published?'published':'draft',format:'PASS',linksChecked:linkCount,mermaidBlocks:code(lecture,'mermaid').length,baselineExamplesPreserved:true};
 const ap=path.join(dir,'04-assessment/draft.json');
 if(fs.existsSync(ap)){
  const assessment=json(ap);validateBySchemaName(root,'assessment.schema.json',assessment);
  const review=deterministicAssessmentReview(brief,assessment);assert.equal(review.verdict,'APPROVED');
  assert.equal(assessment.items.length,9);
  assert.equal(new Set(assessment.items.map(i=>i.id)).size,9);
  assert.ok(assessment.items.every(i=>i.answer&&i.explanation&&i.criteria?.length),`${id}: incomplete assessment item`);
  result.assessment={status:'PASS',items:assessment.items.length,coverage:review.coverage};
 }
 results.push(result);
}
fs.writeFileSync(new URL(published?'./published-checks.json':'./draft-checks.json',import.meta.url),JSON.stringify({date:'2026-12-02',results},null,2)+'\n','utf8');
console.log(JSON.stringify(results));
