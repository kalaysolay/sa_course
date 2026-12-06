import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {validateLecturePackageFormat} from '../../src/validation.mjs';
import {flattenTopics,loadCurriculum} from '../../src/curriculum.mjs';
const root='D:/Projects/sa_course';
const before=JSON.parse(fs.readFileSync(new URL('./audit-before.json',import.meta.url),'utf8'));
const topics=flattenTopics(loadCurriculum(root));
const results=[];
for(const original of before.packages){
  const dir=path.join(root,'output',original.package),manifest=JSON.parse(fs.readFileSync(path.join(dir,'lesson-manifest.json'),'utf8'));
  const topic=topics.find(t=>t.topic.id===manifest.topicId).topic;
  const lecture=fs.readFileSync(path.join(dir,'lecture.md'),'utf8');
  assert.deepEqual(validateLecturePackageFormat(lecture,topic),[],manifest.topicId);
  function checkFile(value){if(Array.isArray(value))value.forEach(checkFile);else if(typeof value==='string')assert.ok(fs.existsSync(path.join(dir,value)),`${manifest.topicId}: missing ${value}`);}
  Object.values(manifest.files).forEach(checkFile);
  if(manifest.metrics)checkFile(manifest.metrics);
  assert.equal(manifest.runId,original.manifest.runId);
  for(const name of ['exercises.md','answers.md','sources.md','project/task.md']){
    const content=fs.readFileSync(path.join(dir,name),'utf8');
    assert.ok(!content.includes('\uFFFD'),`${manifest.topicId}/${name}: invalid Unicode`);
    assert.equal((content.match(/^```/gm)||[]).length%2,0,`${name}: unclosed fence`);
  }
  const review=JSON.parse(fs.readFileSync(path.join(dir,'recovery-review.json'),'utf8'));
  for(const entry of review.canonicalArtifacts){
    const sample=fs.readFileSync(path.join(dir,'project/solution',path.basename(entry.path)),'utf8').replaceAll('\r\n','\n');
    const canonical=fs.readFileSync(path.join(root,entry.path),'utf8').replaceAll('\r\n','\n');
    assert.equal(sample,canonical,entry.path);
  }
  if(manifest.topicId==='INT-API-DESIGN'){
    const a=JSON.parse(fs.readFileSync(path.join(dir,'assessment.json'),'utf8'));
    assert.equal(a.items.length,14);
    const prompts=fs.readFileSync(path.join(dir,'exercises.md'),'utf8'),answers=fs.readFileSync(path.join(dir,'answers.md'),'utf8');
    for(const item of a.items){assert.ok(prompts.includes(item.prompt),item.id);assert.ok(answers.includes(item.expectedResult),item.id);}
    for(const lo of manifest.learningOutcomes){assert.ok(a.coverage[lo]?.length,lo);for(const id of a.coverage[lo])assert.ok(a.items.some(i=>i.id===id),id);}
    assert.equal(a.projectRubric.sections.reduce((sum,s)=>sum+s.maxPoints,0),16);
    assert.ok(!prompts.includes('draft-v1.json'));
  }
  results.push({topicId:manifest.topicId,status:'PASS',runId:manifest.runId,diagrams:(lecture.match(/^```mermaid/gm)||[]).length});
}
const result={date:'2026-12-02',checks:results};
fs.writeFileSync(new URL('./checks.json',import.meta.url),JSON.stringify(result,null,2)+'\n','utf8');
console.log(JSON.stringify(result));
