import fs from 'node:fs';
import path from 'node:path';
import {loadProgress,recomputeProgress} from '../../src/progress.mjs';
import {loadCurriculum} from '../../src/curriculum.mjs';
const root='D:/Projects/sa_course';
const json=p=>JSON.parse(fs.readFileSync(p,'utf8'));
const save=(p,d)=>fs.writeFileSync(p,JSON.stringify(d,null,2)+'\n','utf8');
const jobs=[['INT-FILES','20261201T202837Z_INT-FILES_48f4c6'],['INT-SOAP','20261201T202838Z_INT-SOAP_f60769']];
const progress=loadProgress(root);
for(const [id,runId]of jobs){
 const run=path.join(root,'runs',runId),dir=path.join(root,'output/M06',id),request=json(path.join(run,'00-input/revision-request.json'));
 const manifest=json(path.join(dir,'lesson-manifest.json'));
 if(manifest.runId!==runId||manifest.status!=='COMPLETED')throw new Error('Finalize the new run first: '+id);
 manifest.files.projectTask='project/task.md';
 manifest.lessonAssets=fs.readdirSync(path.join(dir,'assets')).filter(f=>fs.statSync(path.join(dir,'assets',f)).isFile()).map(f=>'assets/'+f);
 manifest.enrichment={date:'2026-12-02',previousRunId:request.previousRunId,kind:'targeted_enrichment',report:'course/M06-enrichment-2026-12-02.md'};
 save(path.join(dir,'lesson-manifest.json'),manifest);save(path.join(run,'99-package/lesson-manifest.json'),manifest);
 progress.topics[id].supersedes_run_id=request.previousRunId;
 progress.topics[id].revision_date='2026-12-02';
 progress.topics[id].note=id==='INT-FILES'
  ?'02.12.2026: дополнены эксплуатация, quarantine, состояния поставки, безопасность хранения и журналирования; включён заполненный контракт и 9 заданий. Материалы проверены и опубликованы.'
  :'02.12.2026: добавлены защита транспорта и сообщения, обзор Header/WS-Security, ротация, чек-лист и заполненная карточка HR-вызова; 9 заданий. Материалы проверены и опубликованы.';
}
recomputeProgress(root,loadCurriculum(root),progress);
const registryPath=path.join(root,'references/source-registry.yaml'),registry=json(registryPath);
const evidence=json(path.join(root,'runs',jobs[0][1],'00-input/enrichment-evidence.json'));
for(const s of evidence.sources){
 const value={id:s.id,type:s.id.startsWith('SRC-OASIS')?'official_specification':'official_documentation',title:s.title,publisher:s.id.startsWith('SRC-OASIS')?'OASIS':'OWASP Foundation',availability:'available',location:{type:'web_url',url:s.url},verified_at:'2026-12-02',notes:'Дополнение FILES/SOAP: конкретные основания и границы применения приведены в source pack соответствующего урока.'};
 const i=registry.sources.findIndex(x=>x.id===s.id);if(i<0)registry.sources.push(value);else registry.sources[i]=value;
}
save(registryPath,registry);
console.log(JSON.stringify({status:'published',topics:jobs.map(([id])=>id),summary:progress.summary,next:progress.next_candidate}));
